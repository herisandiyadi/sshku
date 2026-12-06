package id.sshku.app.service

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import id.sshku.app.model.DiskUsageInfo
import id.sshku.app.model.ErrorKind
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.SftpDirectoryListing
import id.sshku.app.model.SftpEntry
import id.sshku.app.model.SftpSortBy
import id.sshku.app.model.SshError
import id.sshku.app.model.SshResult
import id.sshku.app.ssh.AbortSignal
import id.sshku.app.ssh.SshClientManager
import id.sshku.app.tier.TierPolicy
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class ChunkTransferOutcome {
    COMPLETED,
    PAUSED,
    CANCELLED
}

data class ChunkTransferResult(
    val outcome: ChunkTransferOutcome,
    val transferredBytes: Long,
    val totalBytes: Long
)

class SftpService(private val ssh: SshClientManager) {

    fun listDirectory(
        server: ServerConfig,
        requestedPath: String? = null
    ): SshResult<SftpDirectoryListing> {
        return ssh.withSftp(server) { sftp ->
            val targetPath = if (requestedPath.isNullOrBlank()) {
                TierPolicy.normalizePath(sftp.pwd())
            } else {
                TierPolicy.normalizePath(requestedPath)
            }

            @Suppress("UNCHECKED_CAST")
            val rawEntries = sftp.ls(targetPath) as java.util.Vector<ChannelSftp.LsEntry>
            val items = ArrayList<SftpEntry>()
            for (entry in rawEntries) {
                val filename = entry.filename ?: continue
                if (filename == "." || filename == "..") continue
                val attrs = entry.attrs
                val isDir = attrs?.isDir == true
                val isLink = attrs?.isLink == true
                val fullPath = joinPath(targetPath, filename)
                val permInt = (attrs?.permissions ?: 0) and 0xFFF
                val octal = modeToOctalString(permInt)
                val permStr = attrs?.permissionsString ?: "----------"
                items.add(
                    SftpEntry(
                        name = filename,
                        fullPath = fullPath,
                        isDirectory = isDir,
                        isSymlink = isLink,
                        sizeBytes = attrs?.size ?: 0L,
                        permissionsString = permStr,
                        octalPermissions = octal,
                        modifiedEpochSec = (attrs?.mTime ?: 0).toLong()
                    )
                )
            }

            items.sortWith(
                compareByDescending<SftpEntry> { it.isDirectory }
                    .thenBy { it.name.lowercase(Locale.US) }
            )
            SftpDirectoryListing(path = targetPath, entries = items)
        }
    }

    // ==================== STREAMING LARGE FILE DOWNLOAD / UPLOAD WITH OFFSET RESUME ====================

    fun downloadStreamingChunked(
        server: ServerConfig,
        remotePath: String,
        destFile: File,
        resumeFromOffset: Boolean,
        abortSignal: AbortSignal,
        shouldPause: () -> Boolean,
        onProgress: (transferredBytes: Long, totalBytes: Long) -> Unit
    ): SshResult<ChunkTransferResult> {
        val parent = destFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        return ssh.withSftp(server, socketTimeoutMs = 45_000, abortSignal = abortSignal) { sftp ->
            val attrs = sftp.lstat(remotePath)
            val totalBytes = attrs?.size ?: 0L
            var offset = if (resumeFromOffset && destFile.exists()) destFile.length() else 0L
            if (totalBytes in 1..offset) {
                // Already downloaded fully
                onProgress(totalBytes, totalBytes)
                return@withSftp ChunkTransferResult(ChunkTransferOutcome.COMPLETED, totalBytes, totalBytes)
            }
            if (!resumeFromOffset && destFile.exists()) {
                destFile.delete()
                offset = 0L
            }

            onProgress(offset, totalBytes)
            val input = sftp.get(remotePath, null, offset)
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var transferred = offset
            var lastReported = offset
            var outcome = ChunkTransferOutcome.COMPLETED

            FileOutputStream(destFile, offset > 0L).use { fos ->
                input.use { stream ->
                    while (true) {
                        if (abortSignal.isAborted()) {
                            outcome = ChunkTransferOutcome.CANCELLED
                            break
                        }
                        if (shouldPause()) {
                            outcome = ChunkTransferOutcome.PAUSED
                            break
                        }
                        val read = stream.read(buffer)
                        if (read < 0) break
                        fos.write(buffer, 0, read)
                        transferred += read
                        if (transferred - lastReported >= PROGRESS_STEP_BYTES || transferred == totalBytes) {
                            lastReported = transferred
                            onProgress(transferred, totalBytes)
                        }
                    }
                    fos.flush()
                }
            }
            val finalTotal = maxOf(totalBytes, transferred)
            if (outcome == ChunkTransferOutcome.COMPLETED) {
                onProgress(transferred, finalTotal)
            }
            ChunkTransferResult(outcome, transferred, finalTotal)
        }
    }

    fun uploadStreamingChunked(
        server: ServerConfig,
        localFile: File,
        remotePath: String,
        resumeFromOffset: Boolean,
        abortSignal: AbortSignal,
        shouldPause: () -> Boolean,
        onProgress: (transferredBytes: Long, totalBytes: Long) -> Unit
    ): SshResult<ChunkTransferResult> {
        if (!localFile.exists() || !localFile.isFile) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Berkas Lokal Tidak Ditemukan",
                    cause = "Berkas lokal sementara untuk unggahan sudah tidak tersedia."
                )
            )
        }
        val totalBytes = localFile.length()
        return ssh.withSftp(server, socketTimeoutMs = 45_000, abortSignal = abortSignal) { sftp ->
            var offset = 0L
            if (resumeFromOffset) {
                try {
                    val remoteAttrs = sftp.lstat(remotePath)
                    val remoteSize = remoteAttrs?.size ?: 0L
                    if (remoteSize in 1 until totalBytes) {
                        offset = remoteSize
                    } else if (remoteSize >= totalBytes && totalBytes > 0L) {
                        onProgress(totalBytes, totalBytes)
                        return@withSftp ChunkTransferResult(ChunkTransferOutcome.COMPLETED, totalBytes, totalBytes)
                    }
                } catch (_: SftpException) {
                    offset = 0L
                }
            }

            onProgress(offset, totalBytes)
            val mode = if (offset > 0L) ChannelSftp.APPEND else ChannelSftp.OVERWRITE
            // In JSch, APPEND already initializes the remote write offset to the current remote file size.
            val outStream = sftp.put(remotePath, null, mode, 0L)
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var transferred = offset
            var lastReported = offset
            var outcome = ChunkTransferOutcome.COMPLETED

            RandomAccessFile(localFile, "r").use { raf ->
                if (offset > 0L) raf.seek(offset)
                outStream.use { os ->
                    while (true) {
                        if (abortSignal.isAborted()) {
                            outcome = ChunkTransferOutcome.CANCELLED
                            break
                        }
                        if (shouldPause()) {
                            outcome = ChunkTransferOutcome.PAUSED
                            break
                        }
                        val read = raf.read(buffer)
                        if (read < 0) break
                        os.write(buffer, 0, read)
                        transferred += read
                        if (transferred - lastReported >= PROGRESS_STEP_BYTES || transferred == totalBytes) {
                            lastReported = transferred
                            onProgress(transferred, totalBytes)
                        }
                    }
                    os.flush()
                }
            }
            if (outcome == ChunkTransferOutcome.COMPLETED) {
                onProgress(transferred, totalBytes)
            }
            ChunkTransferResult(outcome, transferred, totalBytes)
        }
    }

    // ==================== PREMIUM TEXT EDITOR ====================

    fun readTextFile(server: ServerConfig, remotePath: String, maxBytes: Long = MAX_EDITOR_BYTES): SshResult<String> {
        return ssh.withSftp(server) { sftp ->
            val attrs = sftp.lstat(remotePath)
            val size = attrs?.size ?: 0L
            if (size > maxBytes) {
                throw IllegalArgumentException(
                    "Ukuran berkas (${formatFileSize(size)}) melebihi batas editor teks (${formatFileSize(maxBytes)}). Unduh berkas untuk membukanya."
                )
            }
            val baos = ByteArrayOutputStream()
            sftp.get(remotePath).use { input ->
                val buf = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) {
                        throw IllegalArgumentException("Berkas terlalu besar untuk editor teks.")
                    }
                    baos.write(buf, 0, n)
                }
            }
            String(baos.toByteArray(), StandardCharsets.UTF_8)
        }
    }

    fun writeTextFile(server: ServerConfig, remotePath: String, content: String): SshResult<Unit> {
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        return ssh.withSftp(server) { sftp ->
            ByteArrayInputStream(bytes).use { bais ->
                sftp.put(bais, remotePath, ChannelSftp.OVERWRITE)
            }
        }
    }

    // ==================== CHMOD, DISK USAGE (DF/STATVFS), COPY, MOVE ====================

    fun chmod(server: ServerConfig, remotePath: String, modeInt: Int): SshResult<Unit> {
        val masked = modeInt and 0xFFF
        return ssh.withSftp(server) { sftp ->
            sftp.chmod(masked, remotePath)
        }
    }

    fun getDiskUsage(server: ServerConfig, remotePath: String): SshResult<DiskUsageInfo> {
        val quoted = DockerService.shellQuote(remotePath)
        // Primary: POSIX df -B1 -P (statvfs via df)
        when (val res = ssh.exec(server, "df -B1 -P $quoted 2>&1", timeoutMs = 15_000L)) {
            is SshResult.Success -> {
                if (res.data.exitCode == 0) {
                    val parsed = parseDfPosixOutput(res.data.stdout)
                    if (parsed != null) return SshResult.Success(parsed)
                }
            }
            is SshResult.Failure -> {
                // Fall through to statVFS or return failure
                return res
            }
        }
        // Fallback: SFTP statvfs extension
        return ssh.withSftp(server) { sftp ->
            val vfs = sftp.statVFS(remotePath)
            val total = vfs.size * 1024L
            val avail = vfs.avail * 1024L
            val used = vfs.used * 1024L
            DiskUsageInfo(
                filesystem = "statvfs",
                mountPoint = remotePath,
                totalBytes = total,
                usedBytes = used,
                availableBytes = avail,
                usedPercent = vfs.capacity.coerceIn(0, 100)
            )
        }
    }

    fun copyEntry(server: ServerConfig, entry: SftpEntry, destDirectory: String): SshResult<String> {
        val normDestDir = TierPolicy.normalizePath(destDirectory)
        val destFull = joinPath(normDestDir, entry.name)
        if (destFull == entry.fullPath) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Tujuan Sama Dengan Sumber",
                    cause = "Pilih direktori tujuan yang berbeda untuk menyalin '${entry.name}'."
                )
            )
        }
        val flag = if (entry.isDirectory) "-r " else ""
        val cmd = "cp $flag${DockerService.shellQuote(entry.fullPath)} ${DockerService.shellQuote(destFull)} 2>&1"
        return when (val res = ssh.exec(server, cmd, timeoutMs = 60_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                if (res.data.exitCode != 0) {
                    val err = (res.data.stderr.ifBlank { res.data.stdout }).trim()
                    val kind = if (err.lowercase().contains("permission denied")) {
                        ErrorKind.PERMISSION_DENIED
                    } else {
                        ErrorKind.SFTP_ERROR
                    }
                    SshResult.Failure(
                        SshError(
                            kind = kind,
                            title = "Gagal Menyalin",
                            cause = "Tidak dapat menyalin '${entry.name}' ke $normDestDir.",
                            detail = err
                        )
                    )
                } else {
                    SshResult.Success(destFull)
                }
            }
        }
    }

    fun moveEntry(server: ServerConfig, entry: SftpEntry, destDirectory: String): SshResult<String> {
        val normDestDir = TierPolicy.normalizePath(destDirectory)
        val destFull = joinPath(normDestDir, entry.name)
        if (destFull == entry.fullPath) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Tujuan Sama Dengan Sumber",
                    cause = "Pilih direktori tujuan yang berbeda untuk memindahkan '${entry.name}'."
                )
            )
        }
        return ssh.withSftp(server) { sftp ->
            sftp.rename(entry.fullPath, destFull)
            destFull
        }
    }

    fun deleteEntry(server: ServerConfig, entry: SftpEntry): SshResult<Unit> {
        return ssh.withSftp(server) { sftp ->
            if (entry.isDirectory && !entry.isSymlink) {
                sftp.rmdir(entry.fullPath)
            } else {
                sftp.rm(entry.fullPath)
            }
        }
    }

    fun renameEntry(server: ServerConfig, entry: SftpEntry, newName: String): SshResult<String> {
        val cleanName = sanitizeName(newName)
            ?: return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Nama Baru Tidak Valid",
                    cause = "Nama tidak boleh kosong, '.', '..', atau mengandung '/'."
                )
            )
        val parent = parentPath(entry.fullPath)
        val newFullPath = joinPath(parent, cleanName)
        return ssh.withSftp(server) { sftp ->
            sftp.rename(entry.fullPath, newFullPath)
            newFullPath
        }
    }

    fun makeDirectory(server: ServerConfig, parentDir: String, folderName: String): SshResult<String> {
        val cleanName = sanitizeName(folderName)
            ?: return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Nama Folder Tidak Valid",
                    cause = "Nama folder tidak boleh kosong, '.', '..', atau mengandung '/'."
                )
            )
        val targetPath = joinPath(parentDir, cleanName)
        return ssh.withSftp(server) { sftp ->
            sftp.mkdir(targetPath)
            targetPath
        }
    }

    companion object {
        const val STREAM_BUFFER_BYTES = 32 * 1024
        const val PROGRESS_STEP_BYTES = 32 * 1024L
        const val MAX_EDITOR_BYTES = 2L * 1024L * 1024L

        fun sanitizeName(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == "." || trimmed == ".." || trimmed.contains('/')) {
                return null
            }
            return trimmed
        }

        fun joinPath(dir: String, child: String): String {
            val normDir = TierPolicy.normalizePath(dir)
            val cleanChild = child.trim().trimStart('/')
            return if (normDir == "/") "/$cleanChild" else "$normDir/$cleanChild"
        }

        fun parentPath(path: String): String {
            val norm = TierPolicy.normalizePath(path)
            if (norm == "/") return "/"
            val idx = norm.lastIndexOf('/')
            return if (idx <= 0) "/" else norm.substring(0, idx)
        }

        data class Breadcrumb(val label: String, val fullPath: String)

        fun breadcrumbs(path: String): List<Breadcrumb> {
            val norm = TierPolicy.normalizePath(path)
            val list = ArrayList<Breadcrumb>()
            list.add(Breadcrumb("/", "/"))
            if (norm == "/") return list
            val segs = TierPolicy.pathSegments(norm)
            val sb = StringBuilder()
            for (seg in segs) {
                sb.append('/').append(seg)
                list.add(Breadcrumb(seg, sb.toString()))
            }
            return list
        }

        fun formatFileSize(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
            val mb = kb / 1024.0
            if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
            val gb = mb / 1024.0
            return String.format(Locale.US, "%.2f GB", gb)
        }

        fun modeToOctalString(mode: Int): String {
            return String.format(Locale.US, "%04o", mode and 0xFFF)
        }

        fun parseOctalMode(raw: String): Int? {
            val clean = raw.trim()
            if (clean.isEmpty() || clean.length > 4 || !clean.all { it in '0'..'7' }) return null
            return clean.toIntOrNull(8)
        }

        fun modeToSymbolic(mode: Int): String {
            val bits = intArrayOf(0x100, 0x080, 0x040, 0x020, 0x010, 0x008, 0x004, 0x002, 0x001)
            val chars = charArrayOf('r', 'w', 'x', 'r', 'w', 'x', 'r', 'w', 'x')
            val sb = StringBuilder(9)
            for (i in bits.indices) {
                sb.append(if ((mode and bits[i]) != 0) chars[i] else '-')
            }
            return sb.toString()
        }

        fun parseDfPosixOutput(raw: String): DiskUsageInfo? {
            val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.size < 2) return null
            val dataLine = lines.last()
            val parts = dataLine.split(Regex("\\s+"))
            if (parts.size < 6) return null
            val fs = parts[0]
            val total = parts[1].toLongOrNull() ?: return null
            val used = parts[2].toLongOrNull() ?: return null
            val avail = parts[3].toLongOrNull() ?: return null
            val pct = parts[4].removeSuffix("%").toIntOrNull()
                ?: if (total > 0L) ((used * 100L) / total).toInt().coerceIn(0, 100) else 0
            val mount = parts.drop(5).joinToString(" ")
            return DiskUsageInfo(
                filesystem = fs,
                mountPoint = mount,
                totalBytes = total,
                usedBytes = used,
                availableBytes = avail,
                usedPercent = pct.coerceIn(0, 100)
            )
        }

        fun filterAndSortEntries(
            entries: List<SftpEntry>,
            query: String,
            showHidden: Boolean,
            sortBy: SftpSortBy,
            ascending: Boolean
        ): List<SftpEntry> {
            val q = query.trim().lowercase(Locale.US)
            val filtered = entries.filter { e ->
                (showHidden || !e.isHidden()) &&
                    (q.isEmpty() || e.name.lowercase(Locale.US).contains(q))
            }
            val baseComparator: Comparator<SftpEntry> = when (sortBy) {
                SftpSortBy.NAME -> compareBy { it.name.lowercase(Locale.US) }
                SftpSortBy.SIZE -> compareBy<SftpEntry> { it.sizeBytes }.thenBy { it.name.lowercase(Locale.US) }
                SftpSortBy.DATE -> compareBy<SftpEntry> { it.modifiedEpochSec }.thenBy { it.name.lowercase(Locale.US) }
                SftpSortBy.TYPE -> compareBy<SftpEntry> {
                    if (it.isDirectory) "" else it.name.substringAfterLast('.', "").lowercase(Locale.US)
                }.thenBy { it.name.lowercase(Locale.US) }
            }
            val directed = if (ascending) baseComparator else baseComparator.reversed()
            return filtered.sortedWith(compareByDescending<SftpEntry> { it.isDirectory }.then(directed))
        }
    }
}
