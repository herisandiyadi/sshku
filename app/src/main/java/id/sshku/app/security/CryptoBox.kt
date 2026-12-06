package id.sshku.app.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local AES-256-GCM encryption backed by AndroidKeyStore for server credentials
 * (password, PEM private key, passphrase) and AI BYOK API keys.
 * Also provides pure-JVM helpers for unit testing and salted SHA-256 PIN hashing.
 */
object CryptoBox {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "sshku_master_aes_gcm_v1"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val PREFIX = "enc:v1:"

    @Synchronized
    private fun getOrCreateKeystoreKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
        ks.load(null)
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    fun isEncrypted(value: String?): Boolean {
        return !value.isNullOrEmpty() && value.startsWith(PREFIX)
    }

    fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return try {
            val key = getOrCreateKeystoreKey()
            encryptWithKey(plaintext, key)
        } catch (t: Throwable) {
            throw IllegalStateException("Gagal mengenkripsi rahasia dengan Android Keystore", t)
        }
    }

    fun decrypt(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        if (!stored.startsWith(PREFIX)) {
            // Legacy Sprint 1 plaintext migration path.
            return stored
        }
        return try {
            val key = getOrCreateKeystoreKey()
            decryptWithKey(stored, key)
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * Pure JVM-compatible AES-GCM encryption with an explicit SecretKey.
     * Format: enc:v1:<base64(iv)>:<base64(ciphertext+tag)>
     */
    fun encryptWithKey(plaintext: String, key: SecretKey): String {
        if (plaintext.isEmpty()) return ""
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val enc = Base64.getEncoder()
        return PREFIX + enc.encodeToString(iv) + ":" + enc.encodeToString(ciphertext)
    }

    fun decryptWithKey(encoded: String, key: SecretKey): String {
        if (encoded.isEmpty()) return ""
        if (!encoded.startsWith(PREFIX)) return encoded
        val payload = encoded.removePrefix(PREFIX)
        val parts = payload.split(':')
        if (parts.size != 2) {
            throw IllegalArgumentException("Format ciphertext tidak valid")
        }
        val dec = Base64.getDecoder()
        val iv = dec.decode(parts[0])
        val ciphertext = dec.decode(parts[1])
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plain = cipher.doFinal(ciphertext)
        return String(plain, StandardCharsets.UTF_8)
    }

    fun isKeystoreAvailable(): Boolean {
        return try {
            getOrCreateKeystoreKey()
            true
        } catch (_: Throwable) {
            false
        }
    }
}

object PinHasher {
    private val rng = SecureRandom()

    fun generateSalt(): String {
        val bytes = ByteArray(16)
        rng.nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun hashPin(pin: String, salt: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val data = ("sshku-pin-v1:$salt:$pin").toByteArray(StandardCharsets.UTF_8)
        val digest = md.digest(data)
        return Base64.getEncoder().encodeToString(digest)
    }

    fun verifyPin(pin: String, salt: String, expectedHash: String): Boolean {
        if (pin.isBlank() || salt.isBlank() || expectedHash.isBlank()) return false
        val actual = hashPin(pin, salt)
        return MessageDigest.isEqual(
            actual.toByteArray(StandardCharsets.UTF_8),
            expectedHash.toByteArray(StandardCharsets.UTF_8)
        )
    }

    fun isValidPin(pin: String): Boolean {
        return pin.length in 4..6 && pin.all { it.isDigit() }
    }
}
