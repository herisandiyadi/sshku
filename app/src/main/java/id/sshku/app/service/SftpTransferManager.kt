package id.sshku.app.service

import android.os.Handler
import id.sshku.app.data.AppPreferences
import id.sshku.app.model.SftpEntry
import id.sshku.app.model.SftpTransferJob
import id.sshku.app.model.SshResult
import id.sshku.app.model.TransferDirection
import id.sshku.app.model.TransferState
import id.sshku.app.ssh.AbortSignal
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages SFTP download/upload transfer queue with streaming chunked I/O,
 * pause/resume from byte offset, cancel, retry, and bulk downloads.
 */
class SftpTransferManager(
    private val prefs: AppPreferences,
    private val sftpService: SftpService,
    private val mainHandler: Handler
) {
    private val worker = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private val jobs = ArrayList<SftpTransferJob>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val abortSignals = ConcurrentHashMap<String, AbortSignal>()
    private val listeners = ArrayList<() -> Unit>()

    @Volatile
    private var workerScheduled = false

    fun addListener(listener: () -> Unit) {
        synchronized(lock) {
            if (!listeners.contains(listener)) listeners.add(listener)
        }
    }

    fun getJobs(): List<SftpTransferJob> = synchronized(lock) { jobs.toList() }

    fun activeCount(): Int = synchronized(lock) {
        jobs.count { it.state == TransferState.QUEUED || it.state == TransferState.RUNNING }
    }

    fun enqueueDownload(
        serverId: String,
        serverName: String,
        entry: SftpEntry,
        destDir: File
    ): SftpTransferJob {
        val safeName = entry.name.replace('/', '_')
        val destFile = File(destDir, safeName)
        val job = SftpTransferJob(
            id = UUID.randomUUID().toString(),
            serverId = serverId,
            serverName = serverName,
            direction = TransferDirection.DOWNLOAD,
            fileName = entry.name,
            remotePath = entry.fullPath,
            localPath = destFile.absolutePath,
            totalBytes = entry.sizeBytes,
            transferredBytes = 0L,
            state = TransferState.QUEUED
        )
        addJob(job)
        return job
    }

    fun enqueueBulkDownloads(
        serverId: String,
        serverName: String,
        entries: List<SftpEntry>,
        destDir: File
    ): List<SftpTransferJob> {
        val added = ArrayList<SftpTransferJob>()
        for (e in entries) {
            if (!e.isDirectory) {
                added.add(enqueueDownload(serverId, serverName, e, destDir))
            }
        }
        return added
    }

    fun enqueueUpload(
        serverId: String,
        serverName: String,
        fileName: String,
        remoteDir: String,
        stagedLocalFile: File
    ): SftpTransferJob {
        val remoteTarget = SftpService.joinPath(remoteDir, fileName)
        val job = SftpTransferJob(
            id = UUID.randomUUID().toString(),
            serverId = serverId,
            serverName = serverName,
            direction = TransferDirection.UPLOAD,
            fileName = fileName,
            remotePath = remoteTarget,
            localPath = stagedLocalFile.absolutePath,
            totalBytes = stagedLocalFile.length(),
            transferredBytes = 0L,
            state = TransferState.QUEUED
        )
        addJob(job)
        return job
    }

    fun pause(jobId: String) {
        pauseFlags.computeIfAbsent(jobId) { AtomicBoolean(false) }.set(true)
        synchronized(lock) {
            val idx = jobs.indexOfFirst { it.id == jobId }
            if (idx >= 0 && jobs[idx].state == TransferState.QUEUED) {
                jobs[idx] = jobs[idx].copy(state = TransferState.PAUSED)
            }
        }
        notifyListeners()
    }

    fun resume(jobId: String) {
        pauseFlags[jobId]?.set(false)
        synchronized(lock) {
            val idx = jobs.indexOfFirst { it.id == jobId }
            if (idx >= 0) {
                val cur = jobs[idx]
                if (cur.state == TransferState.PAUSED || cur.state == TransferState.FAILED) {
                    jobs[idx] = cur.copy(state = TransferState.QUEUED, errorMessage = "")
                }
            }
        }
        notifyListeners()
        schedulePump()
    }

    fun cancel(jobId: String) {
        abortSignals[jobId]?.abort()
        var cancelledJob: SftpTransferJob? = null
        synchronized(lock) {
            val idx = jobs.indexOfFirst { it.id == jobId }
            if (idx >= 0) {
                val cur = jobs[idx]
                if (cur.state != TransferState.COMPLETED) {
                    cancelledJob = cur
                    jobs[idx] = cur.copy(state = TransferState.CANCELLED, errorMessage = "Dibatalkan pengguna")
                }
            }
        }
        // Clean up partial local file if download was cancelled
        cancelledJob?.let { j ->
            if (j.direction == TransferDirection.DOWNLOAD) {
                try {
                    File(j.localPath).delete()
                } catch (_: Exception) {
                }
            }
        }
        notifyListeners()
    }

    fun clearFinished() {
        synchronized(lock) {
            jobs.removeAll {
                it.state == TransferState.COMPLETED ||
                    it.state == TransferState.CANCELLED ||
                    it.state == TransferState.FAILED
            }
        }
        notifyListeners()
    }

    fun shutdown() {
        for (sig in abortSignals.values) sig.abort()
        worker.shutdownNow()
    }

    private fun addJob(job: SftpTransferJob) {
        synchronized(lock) {
            jobs.add(0, job)
        }
        notifyListeners()
        schedulePump()
    }

    private fun schedulePump() {
        synchronized(lock) {
            if (workerScheduled) return
            workerScheduled = true
        }
        worker.execute { pumpQueue() }
    }

    private fun pumpQueue() {
        while (true) {
            val nextJob = synchronized(lock) {
                // Process oldest queued job first (FIFO)
                val next = jobs.lastOrNull { it.state == TransferState.QUEUED }
                if (next == null) {
                    workerScheduled = false
                    null
                } else {
                    val idx = jobs.indexOfFirst { it.id == next.id }
                    if (idx >= 0) {
                        jobs[idx] = next.copy(state = TransferState.RUNNING, errorMessage = "")
                    }
                    jobs[idx]
                }
            } ?: return

            notifyListeners()
            executeJob(nextJob)
        }
    }

    private fun executeJob(job: SftpTransferJob) {
        val server = prefs.getServers().firstOrNull { it.id == job.serverId }
        if (server == null) {
            updateJob(job.id) {
                it.copy(state = TransferState.FAILED, errorMessage = "Server sudah tidak ada di daftar.")
            }
            return
        }

        val pauseFlag = pauseFlags.computeIfAbsent(job.id) { AtomicBoolean(false) }
        pauseFlag.set(false)
        val abortSignal = AbortSignal()
        abortSignals[job.id] = abortSignal

        val resumeOffset = job.transferredBytes > 0L || (
            job.direction == TransferDirection.DOWNLOAD && File(job.localPath).let { it.exists() && it.length() > 0L }
            )

        val result = when (job.direction) {
            TransferDirection.DOWNLOAD -> sftpService.downloadStreamingChunked(
                server = server,
                remotePath = job.remotePath,
                destFile = File(job.localPath),
                resumeFromOffset = resumeOffset,
                abortSignal = abortSignal,
                shouldPause = { pauseFlag.get() },
                onProgress = { transferred, total ->
                    updateJob(job.id) {
                        it.copy(
                            transferredBytes = transferred,
                            totalBytes = if (total > 0L) total else it.totalBytes
                        )
                    }
                }
            )
            TransferDirection.UPLOAD -> sftpService.uploadStreamingChunked(
                server = server,
                localFile = File(job.localPath),
                remotePath = job.remotePath,
                resumeFromOffset = resumeOffset,
                abortSignal = abortSignal,
                shouldPause = { pauseFlag.get() },
                onProgress = { transferred, total ->
                    updateJob(job.id) {
                        it.copy(
                            transferredBytes = transferred,
                            totalBytes = if (total > 0L) total else it.totalBytes
                        )
                    }
                }
            )
        }

        abortSignals.remove(job.id)

        when (result) {
            is SshResult.Success -> {
                val r = result.data
                when (r.outcome) {
                    ChunkTransferOutcome.COMPLETED -> {
                        updateJob(job.id) {
                            it.copy(
                                state = TransferState.COMPLETED,
                                transferredBytes = r.transferredBytes,
                                totalBytes = r.totalBytes,
                                errorMessage = ""
                            )
                        }
                        if (job.direction == TransferDirection.UPLOAD) {
                            // Remove staged temp copy once upload finishes
                            try {
                                File(job.localPath).delete()
                            } catch (_: Exception) {
                            }
                        }
                    }
                    ChunkTransferOutcome.PAUSED -> {
                        updateJob(job.id) {
                            it.copy(
                                state = TransferState.PAUSED,
                                transferredBytes = r.transferredBytes,
                                totalBytes = r.totalBytes
                            )
                        }
                    }
                    ChunkTransferOutcome.CANCELLED -> {
                        updateJob(job.id) {
                            it.copy(state = TransferState.CANCELLED, errorMessage = "Dibatalkan pengguna")
                        }
                    }
                }
            }
            is SshResult.Failure -> {
                updateJob(job.id) { cur ->
                    if (cur.state == TransferState.CANCELLED) cur
                    else cur.copy(
                        state = TransferState.FAILED,
                        errorMessage = "${result.error.title}: ${result.error.cause}"
                    )
                }
            }
        }
    }

    private fun updateJob(jobId: String, transform: (SftpTransferJob) -> SftpTransferJob) {
        synchronized(lock) {
            val idx = jobs.indexOfFirst { it.id == jobId }
            if (idx >= 0) {
                jobs[idx] = transform(jobs[idx])
            }
        }
        notifyListeners()
    }

    private fun notifyListeners() {
        val snapshot = synchronized(lock) { listeners.toList() }
        mainHandler.post {
            for (l in snapshot) {
                try {
                    l()
                } catch (_: Exception) {
                }
            }
        }
    }
}
