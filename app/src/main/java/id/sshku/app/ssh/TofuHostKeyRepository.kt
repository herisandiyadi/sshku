package id.sshku.app.ssh

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.UserInfo
import id.sshku.app.data.HostKeyStore
import id.sshku.app.model.HostKeyMismatch
import id.sshku.app.model.HostKeyRecord
import java.security.MessageDigest
import java.util.Base64

/**
 * Trust-On-First-Use (TOFU) HostKeyRepository for JSch.
 * - First connection to host:port saves SHA-256 fingerprint and returns OK.
 * - Subsequent connections verify SHA-256 fingerprint matches saved value.
 * - If fingerprint changes, records mismatch details and returns CHANGED so JSch blocks connection.
 */
class TofuHostKeyRepository(
    private val store: HostKeyStore,
    private val hostPortKey: String
) : HostKeyRepository {

    @Volatile
    var lastMismatch: HostKeyMismatch? = null
        private set

    override fun check(host: String?, key: ByteArray?): Int {
        if (key == null || key.isEmpty()) return HostKeyRepository.NOT_INCLUDED
        val normalizedId = hostPortKey.ifBlank { normalizeHost(host) }
        val actualFp = computeSha256Fingerprint(key)
        val keyType = detectKeyType(key)

        val existing = store.getHostKey(normalizedId)
        if (existing == null) {
            store.saveHostKey(
                HostKeyRecord(
                    hostPort = normalizedId,
                    keyType = keyType,
                    fingerprintSha256 = actualFp,
                    firstSeenMs = System.currentTimeMillis()
                )
            )
            lastMismatch = null
            return HostKeyRepository.OK
        }

        return if (existing.fingerprintSha256 == actualFp) {
            lastMismatch = null
            HostKeyRepository.OK
        } else {
            lastMismatch = HostKeyMismatch(
                hostPort = normalizedId,
                keyType = keyType,
                expectedFingerprint = existing.fingerprintSha256,
                actualFingerprint = actualFp
            )
            HostKeyRepository.CHANGED
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {
        // Handled explicitly via TOFU in check() and user-confirmed trust update.
    }

    override fun remove(host: String?, type: String?) {
        val id = hostPortKey.ifBlank { normalizeHost(host) }
        store.removeHostKey(id)
    }

    override fun remove(host: String?, type: String?, key: ByteArray?) {
        remove(host, type)
    }

    override fun getKnownHostsRepositoryID(): String = "sshku-tofu-store"

    override fun getHostKey(): Array<HostKey> = emptyArray()

    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()

    companion object {
        fun computeSha256Fingerprint(keyBytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(keyBytes)
            val b64 = Base64.getEncoder().withoutPadding().encodeToString(digest)
            return "SHA256:$b64"
        }

        fun detectKeyType(keyBytes: ByteArray): String {
            // SSH wire format starts with uint32 length + ASCII algorithm name (e.g. "ssh-ed25519", "ssh-rsa")
            if (keyBytes.size < 8) return "ssh-key"
            val len = ((keyBytes[0].toInt() and 0xFF) shl 24) or
                ((keyBytes[1].toInt() and 0xFF) shl 16) or
                ((keyBytes[2].toInt() and 0xFF) shl 8) or
                (keyBytes[3].toInt() and 0xFF)
            if (len <= 0 || len > 64 || 4 + len > keyBytes.size) return "ssh-key"
            return try {
                val algo = String(keyBytes, 4, len, Charsets.US_ASCII)
                if (algo.all { it.isLetterOrDigit() || it == '-' || it == '@' || it == '.' }) algo else "ssh-key"
            } catch (_: Exception) {
                "ssh-key"
            }
        }

        fun normalizeHost(host: String?): String {
            if (host.isNullOrBlank()) return "unknown:22"
            // JSch may pass "[host]:port" for non-22 ports
            val clean = host.trim()
            return if (clean.startsWith("[") && clean.contains("]:")) {
                clean.removePrefix("[").replace("]:", ":")
            } else if (clean.contains(":")) {
                clean
            } else {
                "$clean:22"
            }
        }
    }
}
