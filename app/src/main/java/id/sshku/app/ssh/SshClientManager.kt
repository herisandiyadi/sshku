package id.sshku.app.ssh

import android.util.Log
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import id.sshku.app.data.HostKeyStore
import id.sshku.app.model.AuthType
import id.sshku.app.model.ErrorKind
import id.sshku.app.model.ExecOutput
import id.sshku.app.model.HostKeyMismatch
import id.sshku.app.model.HostKeyRecord
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.SshError
import id.sshku.app.model.SshResult
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

class AbortSignal {
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var onCancelHook: (() -> Unit)? = null

    fun isAborted(): Boolean = cancelled.get()

    fun attachHook(hook: () -> Unit) {
        onCancelHook = hook
        if (cancelled.get()) {
            try {
                hook()
            } catch (_: Throwable) {
            }
        }
    }

    fun abort() {
        if (cancelled.compareAndSet(false, true)) {
            try {
                onCancelHook?.invoke()
            } catch (_: Throwable) {
            }
        }
    }
}

class SshClientManager(private val hostKeyStore: HostKeyStore) {

    companion object {
        private const val TAG = "SSHKU.SSH"
        const val DEFAULT_CONNECT_TIMEOUT_MS = 12_000
        const val DEFAULT_SOCKET_TIMEOUT_MS = 20_000
        const val DEFAULT_EXEC_TIMEOUT_MS = 30_000L
        private const val MAX_OUTPUT_BYTES = 512 * 1024

        fun isValidPemPrivateKey(pem: String): Boolean {
            val t = pem.trim()
            return t.contains("-----BEGIN ") && t.contains("PRIVATE KEY-----") && t.contains("-----END ")
        }
    }

    private data class SessionOpenBundle(
        val session: Session,
        val repo: TofuHostKeyRepository
    )

    private fun openSession(
        server: ServerConfig,
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        socketTimeoutMs: Int = DEFAULT_SOCKET_TIMEOUT_MS
    ): SessionOpenBundle {
        val jsch = JSch()
        val repo = TofuHostKeyRepository(hostKeyStore, server.hostKeyId())
        jsch.hostKeyRepository = repo

        if (server.authType == AuthType.PRIVATE_KEY) {
            val pem = server.privateKeyPem.trim()
            if (pem.isEmpty()) {
                throw IllegalArgumentException("Private key PEM belum diisi untuk server '${server.name}'.")
            }
            val prvBytes = pem.toByteArray(StandardCharsets.UTF_8)
            val phraseBytes = if (server.keyPassphrase.isNotEmpty()) {
                server.keyPassphrase.toByteArray(StandardCharsets.UTF_8)
            } else {
                null
            }
            jsch.addIdentity("sshku-${server.id}", prvBytes, null, phraseBytes)
        }

        val session = jsch.getSession(server.username, server.host, server.port)
        if (server.authType == AuthType.PASSWORD) {
            session.setPassword(server.password)
        }
        session.userInfo = SshUserInfo(
            pwd = server.password,
            passphrase = server.keyPassphrase
        )

        val config = Properties()
        // TOFU strict verification: first connection saved automatically, changed key blocks connection.
        config["StrictHostKeyChecking"] = "yes"
        // Disable compression explicitly per BUILD-SPEC when jzlib is absent/unused.
        config["compression.s2c"] = "none"
        config["compression.c2s"] = "none"
        config["PreferredAuthentications"] = if (server.authType == AuthType.PRIVATE_KEY) {
            "publickey,password,keyboard-interactive"
        } else {
            "password,keyboard-interactive,publickey"
        }
        config["MaxAuthTries"] = "3"
        session.setConfig(config)
        session.timeout = socketTimeoutMs

        try {
            session.connect(connectTimeoutMs)
        } catch (t: Throwable) {
            val mismatch = repo.lastMismatch
            if (mismatch != null) {
                throw HostKeyChangedException(mismatch, t)
            }
            throw t
        }
        return SessionOpenBundle(session, repo)
    }

    fun trustChangedHostKey(mismatch: HostKeyMismatch) {
        hostKeyStore.saveHostKey(
            HostKeyRecord(
                hostPort = mismatch.hostPort,
                keyType = mismatch.keyType,
                fingerprintSha256 = mismatch.actualFingerprint,
                firstSeenMs = System.currentTimeMillis()
            )
        )
    }

    fun exec(
        server: ServerConfig,
        command: String,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS,
        abortSignal: AbortSignal? = null
    ): SshResult<ExecOutput> {
        var session: Session? = null
        var channel: ChannelExec? = null
        return try {
            if (abortSignal?.isAborted() == true) {
                return SshResult.Failure(abortedError(command))
            }
            val bundle = openSession(server)
            session = bundle.session
            if (abortSignal?.isAborted() == true) {
                safeClose(null, session)
                return SshResult.Failure(abortedError(command))
            }
            channel = session.openChannel("exec") as ChannelExec
            channel.setCommand(command)
            channel.inputStream = null

            val chRef = channel
            val sessRef = session
            abortSignal?.attachHook {
                safeClose(chRef, sessRef)
            }

            val stdoutStream = channel.inputStream
            val stderrStream = channel.errStream
            channel.connect(DEFAULT_CONNECT_TIMEOUT_MS)

            val stdoutBuf = ByteArrayOutputStream()
            val stderrBuf = ByteArrayOutputStream()

            val outReader = Thread { readBounded(stdoutStream, stdoutBuf, MAX_OUTPUT_BYTES) }
            val errReader = Thread { readBounded(stderrStream, stderrBuf, MAX_OUTPUT_BYTES) }
            outReader.start()
            errReader.start()

            val deadline = System.currentTimeMillis() + timeoutMs
            while (!channel.isClosed) {
                if (abortSignal?.isAborted() == true) {
                    safeClose(channel, session)
                    return SshResult.Failure(abortedError(command))
                }
                if (System.currentTimeMillis() > deadline) {
                    channel.disconnect()
                    return SshResult.Failure(
                        SshError(
                            kind = ErrorKind.TIMEOUT,
                            title = "Waktu Eksekusi Habis",
                            cause = "Perintah tidak selesai dalam ${timeoutMs / 1000} detik di ${server.host}:${server.port}.",
                            detail = "timeout=${timeoutMs}ms"
                        )
                    )
                }
                Thread.sleep(40)
            }

            outReader.join(2000)
            errReader.join(2000)

            if (abortSignal?.isAborted() == true) {
                return SshResult.Failure(abortedError(command))
            }

            val exitCode = channel.exitStatus
            val stdout = stdoutBuf.toString(StandardCharsets.UTF_8.name())
            val stderr = stderrBuf.toString(StandardCharsets.UTF_8.name())

            SshResult.Success(
                ExecOutput(
                    command = command,
                    stdout = stdout,
                    stderr = stderr,
                    exitCode = exitCode
                )
            )
        } catch (t: Throwable) {
            if (abortSignal?.isAborted() == true) {
                return SshResult.Failure(abortedError(command))
            }
            Log.w(TAG, "SSH exec error on ${server.host}:${server.port}: ${t.javaClass.simpleName}")
            SshResult.Failure(mapThrowable(t, server))
        } finally {
            safeClose(channel, session)
        }
    }

    fun <T> withSftp(
        server: ServerConfig,
        socketTimeoutMs: Int = DEFAULT_SOCKET_TIMEOUT_MS,
        abortSignal: AbortSignal? = null,
        block: (ChannelSftp) -> T
    ): SshResult<T> {
        var session: Session? = null
        var channel: ChannelSftp? = null
        return try {
            if (abortSignal?.isAborted() == true) {
                return SshResult.Failure(abortedError("SFTP"))
            }
            val bundle = openSession(server, socketTimeoutMs = socketTimeoutMs)
            session = bundle.session
            channel = session.openChannel("sftp") as ChannelSftp
            val chRef = channel
            val sessRef = session
            abortSignal?.attachHook {
                safeClose(chRef, sessRef)
            }
            channel.connect(DEFAULT_CONNECT_TIMEOUT_MS)
            val data = block(channel)
            SshResult.Success(data)
        } catch (t: Throwable) {
            if (abortSignal?.isAborted() == true) {
                return SshResult.Failure(abortedError("SFTP"))
            }
            Log.w(TAG, "SFTP error on ${server.host}:${server.port}: ${t.javaClass.simpleName}")
            SshResult.Failure(mapThrowable(t, server))
        } finally {
            safeClose(channel, session)
        }
    }

    private fun abortedError(label: String): SshError = SshError(
        kind = ErrorKind.ABORTED,
        title = "Tugas Dihentikan (Aborted)",
        cause = "Eksekusi '$label' dibatalkan oleh pengguna.",
        detail = "aborted_by_user"
    )

    private fun readBounded(input: InputStream, output: ByteArrayOutputStream, maxBytes: Int) {
        val buffer = ByteArray(4096)
        var total = 0
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (total < maxBytes) {
                    val toWrite = minOf(read, maxBytes - total)
                    output.write(buffer, 0, toWrite)
                    total += toWrite
                }
            }
        } catch (_: IOException) {
            // Stream closed on disconnect, timeout, or abort.
        }
    }

    private fun safeClose(channel: com.jcraft.jsch.Channel?, session: Session?) {
        try {
            if (channel != null && channel.isConnected) {
                channel.disconnect()
            }
        } catch (_: Throwable) {
        }
        try {
            if (session != null && session.isConnected) {
                session.disconnect()
            }
        } catch (_: Throwable) {
        }
    }

    fun mapThrowable(t: Throwable, server: ServerConfig): SshError {
        if (t is HostKeyChangedException) {
            val m = t.mismatch
            return SshError(
                kind = ErrorKind.HOST_KEY_CHANGED,
                title = "Peringatan: Host Key Berubah!",
                cause = "Fingerprint SSH untuk ${m.hostPort} berbeda dari yang tersimpan sebelumnya. Ini dapat menandakan serangan MITM atau reinstall server.",
                detail = "Tersimpan: ${m.expectedFingerprint}\nSaat ini : ${m.actualFingerprint}\nTipe     : ${m.keyType}",
                hostKeyMismatch = m
            )
        }

        val rawMsg = sanitize(t.message ?: t.javaClass.simpleName, server)
        val lower = rawMsg.lowercase()

        if (t is SftpException) {
            return when (t.id) {
                ChannelSftp.SSH_FX_PERMISSION_DENIED -> SshError(
                    kind = ErrorKind.PERMISSION_DENIED,
                    title = "Izin Ditolak",
                    cause = "User '${server.username}' tidak memiliki izin untuk aksi SFTP ini.",
                    detail = rawMsg
                )
                ChannelSftp.SSH_FX_NO_SUCH_FILE -> SshError(
                    kind = ErrorKind.SFTP_ERROR,
                    title = "Berkas atau Folder Tidak Ditemukan",
                    cause = "Path tujuan tidak ada atau sudah dipindahkan/dihapus.",
                    detail = rawMsg
                )
                ChannelSftp.SSH_FX_CONNECTION_LOST, ChannelSftp.SSH_FX_NO_CONNECTION -> SshError(
                    kind = ErrorKind.DISCONNECTED,
                    title = "Koneksi SFTP Terputus",
                    cause = "Sesi SFTP ke ${server.host}:${server.port} terputus. Posisi direktori tetap dipertahankan.",
                    detail = rawMsg
                )
                ChannelSftp.SSH_FX_FAILURE -> SshError(
                    kind = ErrorKind.SFTP_ERROR,
                    title = "Aksi SFTP Gagal",
                    cause = "Operasi gagal (misalnya folder tidak kosong, nama sudah ada, atau disk penuh).",
                    detail = rawMsg
                )
                else -> SshError(
                    kind = ErrorKind.SFTP_ERROR,
                    title = "Kesalahan SFTP",
                    cause = "Server menolak atau gagal memproses permintaan SFTP.",
                    detail = rawMsg
                )
            }
        }

        val root = rootCause(t)
        val rootLower = sanitize(root.message ?: "", server).lowercase()

        return when {
            lower.contains("hostkey has been changed") || lower.contains("reject hostkey") -> {
                SshError(
                    kind = ErrorKind.HOST_KEY_CHANGED,
                    title = "Peringatan: Host Key Berubah!",
                    cause = "Fingerprint SSH server ${server.hostKeyId()} berubah atau ditolak.",
                    detail = rawMsg
                )
            }
            lower.contains("invalid privatekey") || lower.contains("userauth fail") -> {
                SshError(
                    kind = ErrorKind.AUTH_FAILED,
                    title = "Autentikasi SSH Key Gagal",
                    cause = "Private key PEM tidak valid, passphrase salah, atau public key tidak terdaftar di server ${server.host}.",
                    detail = rawMsg
                )
            }
            t is SocketTimeoutException || root is SocketTimeoutException ||
                lower.contains("timeout") || lower.contains("timed out") || rootLower.contains("timed out") -> {
                SshError(
                    kind = ErrorKind.TIMEOUT,
                    title = "Koneksi Timeout",
                    cause = "Server ${server.host}:${server.port} tidak merespons tepat waktu. Periksa jaringan, IP, atau firewall.",
                    detail = rawMsg
                )
            }
            lower.contains("auth fail") || lower.contains("auth cancel") ||
                lower.contains("authentication") -> {
                SshError(
                    kind = ErrorKind.AUTH_FAILED,
                    title = "Autentikasi Gagal",
                    cause = if (server.authType == AuthType.PRIVATE_KEY) {
                        "SSH Private Key atau passphrase ditolak oleh ${server.host} untuk user '${server.username}'."
                    } else {
                        "Username '${server.username}' atau password ditolak oleh ${server.host}."
                    },
                    detail = rawMsg
                )
            }
            lower.contains("permission denied") -> {
                SshError(
                    kind = ErrorKind.PERMISSION_DENIED,
                    title = "Izin Ditolak",
                    cause = "Akses ditolak oleh server untuk akun '${server.username}'.",
                    detail = rawMsg
                )
            }
            t is UnknownHostException || root is UnknownHostException -> {
                SshError(
                    kind = ErrorKind.HOST_UNREACHABLE,
                    title = "Host Tidak Ditemukan",
                    cause = "Nama host '${server.host}' tidak dapat di-resolve. Periksa alamat host atau DNS.",
                    detail = rawMsg
                )
            }
            t is ConnectException || root is ConnectException ||
                t is NoRouteToHostException || root is NoRouteToHostException ||
                lower.contains("connection refused") || lower.contains("unreachable") -> {
                SshError(
                    kind = ErrorKind.HOST_UNREACHABLE,
                    title = "Server Tidak Terjangkau",
                    cause = "Tidak dapat terhubung ke ${server.host}:${server.port} (koneksi ditolak atau tidak ada rute).",
                    detail = rawMsg
                )
            }
            t is SocketException || root is SocketException ||
                lower.contains("session is down") || lower.contains("connection reset") ||
                lower.contains("broken pipe") || lower.contains("eof") || lower.contains("disconnect") -> {
                SshError(
                    kind = ErrorKind.DISCONNECTED,
                    title = "Koneksi Terputus",
                    cause = "Sesi SSH ke ${server.host}:${server.port} terputus sebelum operasi selesai.",
                    detail = rawMsg
                )
            }
            t is JSchException -> {
                SshError(
                    kind = ErrorKind.DISCONNECTED,
                    title = "Gagal Terhubung SSH",
                    cause = "Gagal membuka sesi SSH ke ${server.host}:${server.port}.",
                    detail = rawMsg
                )
            }
            else -> {
                SshError(
                    kind = ErrorKind.UNKNOWN,
                    title = "Terjadi Kesalahan",
                    cause = "Operasi gagal pada ${server.host}:${server.port}.",
                    detail = rawMsg
                )
            }
        }
    }

    private fun rootCause(t: Throwable): Throwable {
        var cur = t
        var depth = 0
        while (cur.cause != null && cur.cause !== cur && depth < 10) {
            cur = cur.cause!!
            depth++
        }
        return cur
    }

    private fun sanitize(message: String, server: ServerConfig): String {
        var clean = message
        if (server.password.isNotEmpty()) clean = clean.replace(server.password, "***")
        if (server.keyPassphrase.isNotEmpty()) clean = clean.replace(server.keyPassphrase, "***")
        if (server.privateKeyPem.isNotEmpty()) clean = clean.replace(server.privateKeyPem, "[REDACTED_KEY]")
        return clean
    }

    private class HostKeyChangedException(
        val mismatch: HostKeyMismatch,
        cause: Throwable?
    ) : RuntimeException("Host key changed for ${mismatch.hostPort}", cause)

    private class SshUserInfo(
        private val pwd: String,
        private val passphrase: String
    ) : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = passphrase.ifEmpty { null }
        override fun getPassword(): String = pwd
        override fun promptPassword(message: String?): Boolean = pwd.isNotEmpty()
        override fun promptPassphrase(message: String?): Boolean = passphrase.isNotEmpty()
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) {}
        override fun promptKeyboardInteractive(
            destination: String?,
            name: String?,
            instruction: String?,
            prompt: Array<out String>?,
            echo: BooleanArray?
        ): Array<String> {
            val count = prompt?.size ?: 0
            return Array(count) { pwd }
        }
    }
}
