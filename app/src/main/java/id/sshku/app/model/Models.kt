package id.sshku.app.model

enum class Tier(
    val key: String,
    val label: String,
    val priceLabel: String,
    val summary: String
) {
    FREE(
        key = "free",
        label = "Free",
        priceLabel = "Gratis",
        summary = "Inti SSH + Docker Containers (Start/Stop/Restart/Remove/Logs) gratis penuh. SFTP mode teaser (server #1, kedalaman maks 2, baca saja)."
    ),
    PRO(
        key = "pro",
        label = "Pro",
        priceLabel = "$3.99/bln",
        summary = "Semua fitur Free + Docker Images, Volumes, Networks & Exec + SFTP penuh semua server (transfer antrean pause/resume, bulk download, chmod, bookmark, copy/move)."
    ),
    PREMIUM(
        key = "premium",
        label = "Premium",
        priceLabel = "$9.99/bln",
        summary = "Semua fitur Pro + Docker Stats live, Compose, Creation Wizard, Formulas 1-ketuk + Editor Teks SFTP (syntax highlight) + AI Agent Terminal (BYOK)."
    );

    fun isAtLeast(required: Tier): Boolean = this.ordinal >= required.ordinal

    companion object {
        fun fromKey(key: String?): Tier {
            return values().firstOrNull { it.key.equals(key, ignoreCase = true) } ?: FREE
        }
    }
}

enum class AuthType(val key: String, val label: String) {
    PASSWORD("password", "Password"),
    PRIVATE_KEY("private_key", "SSH Private Key (PEM)");

    companion object {
        fun fromKey(key: String?): AuthType {
            return values().firstOrNull { it.key.equals(key, ignoreCase = true) } ?: PASSWORD
        }
    }
}

data class ServerConfig(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val password: String = "",
    val groupName: String = DEFAULT_GROUP,
    val authType: AuthType = AuthType.PASSWORD,
    val privateKeyPem: String = "",
    val keyPassphrase: String = ""
) {
    fun displayEndpoint(): String = "$username@$host:$port"

    fun hostKeyId(): String = "$host:$port"

    fun normalizedGroup(): String = groupName.trim().ifBlank { DEFAULT_GROUP }

    // Never expose secrets in logs or string conversions.
    override fun toString(): String {
        val keyState = if (privateKeyPem.isNotBlank()) "PEM(***)" else "none"
        val passState = if (password.isNotBlank()) "***" else ""
        val phraseState = if (keyPassphrase.isNotBlank()) "***" else ""
        return "ServerConfig(id='$id', name='$name', group='${normalizedGroup()}', host='$host', port=$port, username='$username', authType=${authType.key}, password='$passState', privateKey='$keyState', passphrase='$phraseState')"
    }

    companion object {
        const val DEFAULT_GROUP = "Umum"
    }
}

data class HostKeyRecord(
    val hostPort: String,
    val keyType: String,
    val fingerprintSha256: String,
    val firstSeenMs: Long
)

data class HostKeyMismatch(
    val hostPort: String,
    val keyType: String,
    val expectedFingerprint: String,
    val actualFingerprint: String
)

data class QuickCommand(
    val id: String,
    val label: String,
    val command: String
)

enum class ErrorKind {
    TIMEOUT,
    DISCONNECTED,
    AUTH_FAILED,
    HOST_KEY_CHANGED,
    PERMISSION_DENIED,
    HOST_UNREACHABLE,
    DOCKER_NOT_FOUND,
    DOCKER_DAEMON_UNAVAILABLE,
    SFTP_ERROR,
    INVALID_INPUT,
    ABORTED,
    AI_CONFIG_ERROR,
    AI_PROVIDER_ERROR,
    AI_BLOCKED,
    UNKNOWN
}

data class SshError(
    val kind: ErrorKind,
    val title: String,
    val cause: String,
    val detail: String = "",
    val hostKeyMismatch: HostKeyMismatch? = null
)

sealed class SshResult<out T> {
    data class Success<T>(val data: T) : SshResult<T>()
    data class Failure(val error: SshError) : SshResult<Nothing>()
}

data class ExecOutput(
    val command: String,
    val stdout: String,
    val stderr: String,
    val exitCode: Int
)

data class TerminalHistoryEntry(
    val timestampMs: Long,
    val serverId: String,
    val serverName: String,
    val command: String,
    val stdout: String,
    val stderr: String,
    val exitCode: Int?,
    val error: SshError? = null
)

// ==================== DOCKER MODELS ====================

data class DockerContainer(
    val id: String,
    val shortId: String,
    val name: String,
    val image: String,
    val status: String,
    val state: String,
    val ports: String,
    val createdAt: String,
    val runningFor: String
) {
    fun isRunning(): Boolean {
        return state.equals("running", ignoreCase = true) ||
            status.startsWith("Up", ignoreCase = true)
    }
}

enum class DockerAction(val commandWord: String, val label: String) {
    START("start", "Mulai"),
    STOP("stop", "Hentikan"),
    RESTART("restart", "Muat Ulang"),
    REMOVE("rm", "Hapus")
}

sealed class DockerListResult {
    data class Containers(val items: List<DockerContainer>) : DockerListResult()
    data class DockerNotFound(val message: String, val detail: String) : DockerListResult()
    data class Error(val error: SshError) : DockerListResult()
}

data class DockerContainerCache(
    val serverId: String,
    val savedAtMs: Long,
    val containers: List<DockerContainer>
)

data class DockerImage(
    val id: String,
    val shortId: String,
    val repository: String,
    val tag: String,
    val size: String,
    val createdSince: String
) {
    fun displayName(): String = if (tag.isBlank() || tag == "<none>") repository else "$repository:$tag"
}

data class DockerVolume(
    val name: String,
    val driver: String,
    val mountpoint: String = "",
    val scope: String = ""
)

enum class DockerRoute(val badgeLabel: String, val shortLabel: String, val description: String) {
    SSH_FALLBACK(
        badgeLabel = "Jalur: SSH Fallback",
        shortLabel = "SSH Fallback",
        description = "docker_commander_server tidak terdeteksi di host; semua operasi Docker dirutekan langsung melalui SSH."
    ),
    COMMANDER_DETECTED_SSH_ROUTE(
        badgeLabel = "Commander terdeteksi → Jalur SSH",
        shortLabel = "Commander → SSH",
        description = "docker_commander_server terdeteksi di host, tetapi protokol klien HTTP/WebSocket internalnya (Dart DockerHostRemote) tidak memiliki spesifikasi publik lintas bahasa; routing tetap otomatis menggunakan jalur SSH yang terverifikasi."
    ),
    UNAVAILABLE(
        badgeLabel = "Jalur: Docker Tidak Tersedia",
        shortLabel = "Tidak Tersedia",
        description = "Binary Docker tidak terpasang atau Docker daemon tidak dapat diakses oleh user SSH aktif."
    )
}

data class DockerProbeResult(
    val serverId: String,
    val route: DockerRoute,
    val dockerAvailable: Boolean,
    val dockerVersion: String = "",
    val dockerDaemonReady: Boolean = false,
    val commanderDetected: Boolean = false,
    val commanderPortOpen: Boolean = false,
    val commanderPort: Int = 8099,
    val commanderProcessInfo: String = "",
    val detail: String = "",
    val probedAtMs: Long = System.currentTimeMillis()
)

data class DockerNetwork(
    val id: String,
    val shortId: String,
    val name: String,
    val driver: String,
    val scope: String,
    val internal: Boolean = false,
    val ipv6: Boolean = false
) {
    fun isBuiltIn(): Boolean = name in BUILT_IN_NAMES

    companion object {
        val BUILT_IN_NAMES = setOf("bridge", "host", "none")
    }
}

data class DockerNetworkCreateSpec(
    val name: String,
    val driver: String = "bridge",
    val subnet: String = "",
    val gateway: String = "",
    val internal: Boolean = false
)

data class DockerNetworkContainerAttachment(
    val containerId: String,
    val containerName: String,
    val ipv4Address: String = ""
)

data class DockerContainerStat(
    val id: String,
    val name: String,
    val cpuPerc: String,
    val memUsage: String,
    val memPerc: String,
    val netIO: String,
    val blockIO: String,
    val pids: String
)

data class DockerComposeProject(
    val name: String,
    val status: String,
    val configFiles: String
)

enum class ComposeAction(val commandWord: String, val label: String) {
    UP("up -d", "Up (-d)"),
    DOWN("down", "Down"),
    RESTART("restart", "Restart")
}

data class DockerCreateSpec(
    val image: String,
    val containerName: String,
    val ports: List<String> = emptyList(),
    val envVars: List<String> = emptyList(),
    val restartPolicy: String = "unless-stopped"
)

data class DockerFormula(
    val id: String,
    val name: String,
    val category: String,
    val image: String,
    val defaultName: String,
    val defaultPorts: List<String>,
    val defaultEnv: List<String>,
    val summary: String
)

// ==================== SFTP MODELS ====================

data class SftpEntry(
    val name: String,
    val fullPath: String,
    val isDirectory: Boolean,
    val isSymlink: Boolean,
    val sizeBytes: Long,
    val permissionsString: String,
    val octalPermissions: String,
    val modifiedEpochSec: Long
) {
    fun isHidden(): Boolean = name.startsWith(".")
}

data class SftpDirectoryListing(
    val path: String,
    val entries: List<SftpEntry>
)

data class SftpBookmark(
    val id: String,
    val label: String,
    val path: String
)

data class DiskUsageInfo(
    val filesystem: String,
    val mountPoint: String,
    val totalBytes: Long,
    val usedBytes: Long,
    val availableBytes: Long,
    val usedPercent: Int
)

enum class SftpSortBy(val label: String) {
    NAME("Nama"),
    SIZE("Ukuran"),
    DATE("Tanggal"),
    TYPE("Tipe")
}

enum class TransferDirection(val label: String) {
    DOWNLOAD("Unduh"),
    UPLOAD("Unggah")
}

enum class TransferState(val label: String) {
    QUEUED("Antre"),
    RUNNING("Berjalan"),
    PAUSED("Dijeda"),
    COMPLETED("Selesai"),
    FAILED("Gagal"),
    CANCELLED("Dibatalkan")
}

data class SftpTransferJob(
    val id: String,
    val serverId: String,
    val serverName: String,
    val direction: TransferDirection,
    val fileName: String,
    val remotePath: String,
    val localPath: String,
    val totalBytes: Long,
    val transferredBytes: Long = 0L,
    val state: TransferState = TransferState.QUEUED,
    val errorMessage: String = ""
) {
    fun progressPercent(): Int {
        if (totalBytes <= 0L) return if (state == TransferState.COMPLETED) 100 else 0
        return ((transferredBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
    }
}

// ==================== AI AGENT MODELS ====================

enum class AiProvider(
    val key: String,
    val label: String,
    val defaultModel: String,
    val endpointHint: String
) {
    OPENAI("openai", "OpenAI", "gpt-4o-mini", "api.openai.com"),
    GEMINI("gemini", "Google Gemini", "gemini-2.0-flash", "generativelanguage.googleapis.com"),
    CLAUDE("claude", "Anthropic Claude", "claude-3-5-haiku-latest", "api.anthropic.com"),
    CUSTOM("custom", "Custom", "", "https://api.example.com/v1");

    fun settingsLabel(): String = if (this == CUSTOM) "Custom (OpenAI-compatible)" else label

    fun requiresApiKey(): Boolean = this != CUSTOM

    companion object {
        fun fromKey(key: String?): AiProvider {
            return values().firstOrNull { it.key.equals(key, ignoreCase = true) } ?: OPENAI
        }
    }
}

enum class AiRiskLevel(val label: String) {
    SAFE("Safe"),
    CAUTION("Caution"),
    DANGEROUS("Dangerous")
}

data class AiSafetyAssessment(
    val riskLevel: AiRiskLevel,
    val isBlocked: Boolean,
    val reason: String,
    val matchedRule: String = ""
)

data class AiCommandProposal(
    val prompt: String,
    val provider: AiProvider,
    val model: String,
    val command: String,
    val explanation: String,
    val safety: AiSafetyAssessment
)

data class AiConnectionTestResult(
    val provider: AiProvider,
    val model: String,
    val success: Boolean,
    val latencyMs: Long,
    val httpStatus: Int? = null,
    val message: String,
    val detail: String = ""
)

enum class AiStepStatus(val label: String) {
    PENDING("Menunggu Konfirmasi"),
    RUNNING("Berjalan"),
    SUCCESS("Berhasil"),
    FAILED("Gagal"),
    BLOCKED("Diblokir"),
    SKIPPED("Dilewati"),
    ABORTED("Dihentikan")
}

enum class AiTaskStatus(val label: String) {
    PLANNED("Direncanakan"),
    IN_PROGRESS("Berjalan"),
    COMPLETED("Selesai"),
    FAILED("Gagal"),
    BLOCKED("Diblokir"),
    ABORTED("Dibatalkan")
}

data class AiPlanStep(
    val index: Int,
    val title: String,
    val command: String,
    val explanation: String,
    val safety: AiSafetyAssessment,
    val status: AiStepStatus = if (safety.isBlocked) AiStepStatus.BLOCKED else AiStepStatus.PENDING,
    val exitCode: Int? = null,
    val outputSummary: String = "",
    val errorMessage: String = ""
)

data class AiCommandPlan(
    val id: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val serverId: String,
    val serverName: String,
    val provider: AiProvider,
    val model: String,
    val prompt: String,
    val summary: String,
    val steps: List<AiPlanStep>,
    val status: AiTaskStatus,
    val currentStepIndex: Int = 0,
    val haltedReason: String = ""
) {
    fun completedStepsCount(): Int = steps.count { it.status == AiStepStatus.SUCCESS }

    fun hasNextExecutableStep(): Boolean {
        if (status == AiTaskStatus.COMPLETED || status == AiTaskStatus.FAILED ||
            status == AiTaskStatus.BLOCKED || status == AiTaskStatus.ABORTED
        ) {
            return false
        }
        return currentStepIndex in steps.indices && steps[currentStepIndex].status == AiStepStatus.PENDING
    }

    fun nextPendingStep(): AiPlanStep? = if (hasNextExecutableStep()) steps[currentStepIndex] else null
}

data class AiHistoryEntry(
    val timestampMs: Long,
    val serverId: String,
    val serverName: String,
    val provider: String,
    val prompt: String,
    val command: String,
    val riskLevel: AiRiskLevel,
    val blocked: Boolean,
    val executed: Boolean,
    val exitCode: Int? = null,
    val outputPreview: String = ""
)

data class SandboxSubscription(
    val activeTier: Tier,
    val purchasedTier: Tier,
    val receiptId: String,
    val purchasedAtMs: Long
)
