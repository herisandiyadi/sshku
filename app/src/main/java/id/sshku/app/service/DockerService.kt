package id.sshku.app.service

import id.sshku.app.model.ComposeAction
import id.sshku.app.model.DockerAction
import id.sshku.app.model.DockerComposeProject
import id.sshku.app.model.DockerContainer
import id.sshku.app.model.DockerContainerStat
import id.sshku.app.model.DockerCreateSpec
import id.sshku.app.model.DockerFormula
import id.sshku.app.model.DockerImage
import id.sshku.app.model.DockerListResult
import id.sshku.app.model.DockerNetwork
import id.sshku.app.model.DockerNetworkContainerAttachment
import id.sshku.app.model.DockerNetworkCreateSpec
import id.sshku.app.model.DockerProbeResult
import id.sshku.app.model.DockerRoute
import id.sshku.app.model.DockerVolume
import id.sshku.app.model.ErrorKind
import id.sshku.app.model.ExecOutput
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.SshError
import id.sshku.app.model.SshResult
import id.sshku.app.ssh.SshClientManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * SSH-backed implementation of DockerBackend.
 */
class DockerSshBackend(private val ssh: SshClientManager) : DockerBackend {

    override val backendId: String = "ssh"

    override fun probeConnection(server: ServerConfig): SshResult<DockerProbeResult> {
        val cmd = DockerConnectionProbe.buildProbeShellCommand()
        return when (val res = ssh.exec(server, cmd, timeoutMs = 15_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val parsed = DockerConnectionProbe.parseProbeOutput(
                    serverId = server.id,
                    rawOutput = res.data.stdout
                )
                SshResult.Success(parsed)
            }
        }
    }

    // ==================== SPRINT 1: CONTAINERS (FREE) ====================

    override fun listContainers(server: ServerConfig): DockerListResult {
        val cmd = "docker ps -a --format '{{json .}}'"
        return when (val res = ssh.exec(server, cmd)) {
            is SshResult.Failure -> DockerListResult.Error(res.error)
            is SshResult.Success -> {
                val out = res.data
                val combinedErr = (out.stderr.ifBlank { out.stdout }).trim()
                val lowerErr = combinedErr.lowercase()

                if (DockerService.isDockerNotFound(out.exitCode, lowerErr)) {
                    return DockerListResult.DockerNotFound(
                        message = "Docker tidak ditemukan di server ${server.name}.",
                        detail = combinedErr.ifBlank { "Exit code ${out.exitCode}" }
                    )
                }

                if (out.exitCode != 0) {
                    return DockerListResult.Error(DockerService.classifyDockerError(out.exitCode, combinedErr, server))
                }

                val containers = DockerService.parseDockerPsJsonLines(out.stdout)
                DockerListResult.Containers(containers)
            }
        }
    }

    override fun performAction(
        server: ServerConfig,
        container: DockerContainer,
        action: DockerAction,
        forceRemove: Boolean
    ): SshResult<String> {
        val target = DockerService.shellQuote(container.id.ifBlank { container.name })
        val cmd = when (action) {
            DockerAction.START -> "docker start $target"
            DockerAction.STOP -> "docker stop $target"
            DockerAction.RESTART -> "docker restart $target"
            DockerAction.REMOVE -> if (forceRemove) "docker rm -f $target" else "docker rm $target"
        }

        return when (val res = ssh.exec(server, cmd, timeoutMs = 45_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    val errText = (out.stderr.ifBlank { out.stdout }).trim()
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, errText, server))
                } else {
                    val msg = out.stdout.trim().ifBlank { "${action.label} berhasil untuk ${container.name}." }
                    SshResult.Success(msg)
                }
            }
        }
    }

    override fun getLogs(
        server: ServerConfig,
        container: DockerContainer,
        tailLines: Int
    ): SshResult<String> {
        val target = DockerService.shellQuote(container.id.ifBlank { container.name })
        val safeTail = tailLines.coerceIn(1, 2000)
        val cmd = "docker logs --tail $safeTail $target 2>&1"
        return when (val res = ssh.exec(server, cmd, timeoutMs = 30_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    val errText = (out.stderr.ifBlank { out.stdout }).trim()
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, errText, server))
                } else {
                    SshResult.Success(out.stdout)
                }
            }
        }
    }

    // ==================== SPRINT 2: IMAGES, VOLUMES, EXEC (PRO) ====================

    override fun listImages(server: ServerConfig): SshResult<List<DockerImage>> {
        val cmd = "docker images --format '{{json .}}'"
        return when (val res = ssh.exec(server, cmd)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(DockerService.parseDockerImagesJsonLines(out.stdout))
                }
            }
        }
    }

    override fun pullImage(server: ServerConfig, imageName: String): SshResult<String> {
        val clean = imageName.trim()
        if (clean.isEmpty() || clean.any { it.isWhitespace() }) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Nama Image Tidak Valid",
                    cause = "Masukkan nama image yang valid tanpa spasi (mis. nginx:alpine)."
                )
            )
        }
        val cmd = "docker pull ${DockerService.shellQuote(clean)} 2>&1"
        return when (val res = ssh.exec(server, cmd, timeoutMs = 180_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim().ifBlank { "Image '$clean' berhasil di-pull." })
                }
            }
        }
    }

    override fun removeImage(server: ServerConfig, image: DockerImage, force: Boolean): SshResult<String> {
        val target = DockerService.shellQuote(image.id.ifBlank { image.displayName() })
        val cmd = if (force) "docker rmi -f $target 2>&1" else "docker rmi $target 2>&1"
        return when (val res = ssh.exec(server, cmd, timeoutMs = 45_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim().ifBlank { "Image '${image.displayName()}' dihapus." })
                }
            }
        }
    }

    override fun listVolumes(server: ServerConfig): SshResult<List<DockerVolume>> {
        val cmd = "docker volume ls --format '{{json .}}'"
        return when (val res = ssh.exec(server, cmd)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(DockerService.parseDockerVolumesJsonLines(out.stdout))
                }
            }
        }
    }

    override fun inspectVolume(server: ServerConfig, volumeName: String): SshResult<String> {
        val cmd = "docker volume inspect ${DockerService.shellQuote(volumeName)} 2>&1"
        return when (val res = ssh.exec(server, cmd)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim())
                }
            }
        }
    }

    // ==================== WAVE 3: NETWORKS MANAGEMENT (PRO) ====================

    override fun listNetworks(server: ServerConfig): SshResult<List<DockerNetwork>> {
        val cmd = "docker network ls --format '{{json .}}'"
        return when (val res = ssh.exec(server, cmd)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(DockerService.parseDockerNetworksJsonLines(out.stdout))
                }
            }
        }
    }

    override fun inspectNetwork(server: ServerConfig, networkIdOrName: String): SshResult<String> {
        val target = networkIdOrName.trim()
        if (target.isEmpty()) {
            return SshResult.Failure(
                SshError(ErrorKind.INVALID_INPUT, "Network Kosong", "Nama atau ID network wajib diisi.")
            )
        }
        val cmd = "docker network inspect ${DockerService.shellQuote(target)} 2>&1"
        return when (val res = ssh.exec(server, cmd)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim())
                }
            }
        }
    }

    override fun createNetwork(server: ServerConfig, spec: DockerNetworkCreateSpec): SshResult<String> {
        val cmd = try {
            DockerService.buildCreateNetworkCommand(spec)
        } catch (e: IllegalArgumentException) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Spesifikasi Network Tidak Valid",
                    cause = e.message ?: "Periksa nama, driver, atau subnet network."
                )
            )
        }
        return when (val res = ssh.exec(server, "$cmd 2>&1", timeoutMs = 30_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim().ifBlank { "Network '${spec.name.trim()}' berhasil dibuat." })
                }
            }
        }
    }

    override fun removeNetwork(server: ServerConfig, network: DockerNetwork): SshResult<String> {
        if (network.isBuiltIn()) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Network Bawaan Tidak Dapat Dihapus",
                    cause = "Network bawaan Docker ('${network.name}') dilindungi dan tidak dapat dihapus."
                )
            )
        }
        val target = DockerService.shellQuote(network.id.ifBlank { network.name })
        val cmd = "docker network rm $target 2>&1"
        return when (val res = ssh.exec(server, cmd, timeoutMs = 30_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim().ifBlank { "Network '${network.name}' dihapus." })
                }
            }
        }
    }

    override fun connectContainerToNetwork(
        server: ServerConfig,
        networkIdOrName: String,
        containerIdOrName: String
    ): SshResult<String> {
        val cmd = try {
            DockerService.buildNetworkConnectCommand(networkIdOrName, containerIdOrName)
        } catch (e: IllegalArgumentException) {
            return SshResult.Failure(
                SshError(ErrorKind.INVALID_INPUT, "Input Connect Tidak Valid", e.message ?: "Periksa nama network/container.")
            )
        }
        return when (val res = ssh.exec(server, "$cmd 2>&1", timeoutMs = 30_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim().ifBlank { "Container '$containerIdOrName' terhubung ke network '$networkIdOrName'." })
                }
            }
        }
    }

    override fun disconnectContainerFromNetwork(
        server: ServerConfig,
        networkIdOrName: String,
        containerIdOrName: String,
        force: Boolean
    ): SshResult<String> {
        val cmd = try {
            DockerService.buildNetworkDisconnectCommand(networkIdOrName, containerIdOrName, force)
        } catch (e: IllegalArgumentException) {
            return SshResult.Failure(
                SshError(ErrorKind.INVALID_INPUT, "Input Disconnect Tidak Valid", e.message ?: "Periksa nama network/container.")
            )
        }
        return when (val res = ssh.exec(server, "$cmd 2>&1", timeoutMs = 30_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim().ifBlank { "Container '$containerIdOrName' diputus dari network '$networkIdOrName'." })
                }
            }
        }
    }

    override fun execInContainer(server: ServerConfig, container: DockerContainer, command: String): SshResult<ExecOutput> {
        val cleanCmd = command.trim()
        if (cleanCmd.isEmpty()) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Perintah Kosong",
                    cause = "Ketik perintah yang ingin dijalankan di dalam container '${container.name}'."
                )
            )
        }
        val target = DockerService.shellQuote(container.id.ifBlank { container.name })
        val fullCmd = "docker exec $target sh -c ${DockerService.shellQuote(cleanCmd)}"
        return ssh.exec(server, fullCmd, timeoutMs = 45_000L)
    }

    // ==================== SPRINT 3-4: STATS, COMPOSE, WIZARD, FORMULAS (PREMIUM) ====================

    override fun getContainerStats(server: ServerConfig): SshResult<List<DockerContainerStat>> {
        val cmd = "docker stats --no-stream --format '{{json .}}'"
        return when (val res = ssh.exec(server, cmd, timeoutMs = 20_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(DockerService.parseDockerStatsJsonLines(out.stdout))
                }
            }
        }
    }

    override fun listComposeProjects(server: ServerConfig): SshResult<List<DockerComposeProject>> {
        val cmd = "docker compose ls --all --format json 2>&1"
        return when (val res = ssh.exec(server, cmd, timeoutMs = 25_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode == 0) {
                    val parsed = DockerService.parseComposeLsJson(out.stdout)
                    if (parsed.isNotEmpty() || out.stdout.trim() == "[]") {
                        return SshResult.Success(parsed)
                    }
                }
                val fallbackCmd =
                    "docker ps -a --filter label=com.docker.compose.project --format '{{.Label \"com.docker.compose.project\"}}|{{.State}}|{{.Label \"com.docker.compose.project.config_files\"}}'"
                when (val fb = ssh.exec(server, fallbackCmd, timeoutMs = 25_000L)) {
                    is SshResult.Failure -> fb
                    is SshResult.Success -> {
                        if (fb.data.exitCode != 0) {
                            SshResult.Failure(
                                DockerService.classifyDockerError(
                                    fb.data.exitCode,
                                    (fb.data.stderr.ifBlank { fb.data.stdout }).trim(),
                                    server
                                )
                            )
                        } else {
                            SshResult.Success(DockerService.parseComposeFallbackLines(fb.data.stdout))
                        }
                    }
                }
            }
        }
    }

    override fun performComposeAction(
        server: ServerConfig,
        project: DockerComposeProject,
        action: ComposeAction
    ): SshResult<String> {
        val cmd = DockerService.buildComposeActionCommand(project, action)
        return when (val res = ssh.exec(server, cmd, timeoutMs = 120_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim().ifBlank { "Compose ${action.label} selesai untuk '${project.name}'." })
                }
            }
        }
    }

    override fun createContainer(server: ServerConfig, spec: DockerCreateSpec): SshResult<String> {
        val cmd = try {
            DockerService.buildCreateCommand(spec)
        } catch (e: IllegalArgumentException) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Spesifikasi Container Tidak Valid",
                    cause = e.message ?: "Periksa input wizard."
                )
            )
        }
        return when (val res = ssh.exec(server, "$cmd 2>&1", timeoutMs = 180_000L)) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val out = res.data
                if (out.exitCode != 0) {
                    SshResult.Failure(DockerService.classifyDockerError(out.exitCode, (out.stderr.ifBlank { out.stdout }).trim(), server))
                } else {
                    SshResult.Success(out.stdout.trim().ifBlank { "Container '${spec.containerName}' berhasil dibuat." })
                }
            }
        }
    }
}

/**
 * Routing facade implementing DockerBackend.
 * Runs Docker connection probe per server and routes commands automatically to SSH backend
 * whenever docker_commander_server is absent (or detected without a publicly documented HTTP client protocol).
 */
class DockerService(
    private val sshBackend: DockerBackend
) : DockerBackend {

    constructor(ssh: SshClientManager) : this(DockerSshBackend(ssh))

    private val probeCache = ConcurrentHashMap<String, DockerProbeResult>()

    override val backendId: String = "router(${sshBackend.backendId})"

    fun getCachedProbe(serverId: String): DockerProbeResult? = probeCache[serverId]

    fun clearProbeCache(serverId: String? = null) {
        if (serverId == null) probeCache.clear() else probeCache.remove(serverId)
    }

    override fun probeConnection(server: ServerConfig): SshResult<DockerProbeResult> {
        return probeConnection(server, forceRefresh = true)
    }

    fun probeConnection(server: ServerConfig, forceRefresh: Boolean): SshResult<DockerProbeResult> {
        if (!forceRefresh) {
            probeCache[server.id]?.let { return SshResult.Success(it) }
        }
        val res = sshBackend.probeConnection(server)
        if (res is SshResult.Success) {
            probeCache[server.id] = res.data
        }
        return res
    }

    /**
     * Resolves the active backend for a given server.
     * Automatic routing selects SSH fallback when docker_commander_server is absent.
     * Even when docker_commander_server is detected on the host, routing remains on SSH because
     * docker_commander_server uses an internal Dart DockerHostRemote transport without a published
     * cross-language HTTP protocol specification.
     */
    fun resolveBackend(server: ServerConfig): DockerBackend {
        val probe = probeCache[server.id]
        return when (probe?.route) {
            DockerRoute.SSH_FALLBACK,
            DockerRoute.COMMANDER_DETECTED_SSH_ROUTE,
            DockerRoute.UNAVAILABLE,
            null -> sshBackend
        }
    }

    override fun listContainers(server: ServerConfig): DockerListResult =
        resolveBackend(server).listContainers(server)

    override fun performAction(
        server: ServerConfig,
        container: DockerContainer,
        action: DockerAction,
        forceRemove: Boolean
    ): SshResult<String> = resolveBackend(server).performAction(server, container, action, forceRemove)

    override fun getLogs(
        server: ServerConfig,
        container: DockerContainer,
        tailLines: Int
    ): SshResult<String> = resolveBackend(server).getLogs(server, container, tailLines)

    override fun listImages(server: ServerConfig): SshResult<List<DockerImage>> =
        resolveBackend(server).listImages(server)

    override fun pullImage(server: ServerConfig, imageName: String): SshResult<String> =
        resolveBackend(server).pullImage(server, imageName)

    override fun removeImage(server: ServerConfig, image: DockerImage, force: Boolean): SshResult<String> =
        resolveBackend(server).removeImage(server, image, force)

    override fun listVolumes(server: ServerConfig): SshResult<List<DockerVolume>> =
        resolveBackend(server).listVolumes(server)

    override fun inspectVolume(server: ServerConfig, volumeName: String): SshResult<String> =
        resolveBackend(server).inspectVolume(server, volumeName)

    override fun listNetworks(server: ServerConfig): SshResult<List<DockerNetwork>> =
        resolveBackend(server).listNetworks(server)

    override fun inspectNetwork(server: ServerConfig, networkIdOrName: String): SshResult<String> =
        resolveBackend(server).inspectNetwork(server, networkIdOrName)

    override fun createNetwork(server: ServerConfig, spec: DockerNetworkCreateSpec): SshResult<String> =
        resolveBackend(server).createNetwork(server, spec)

    override fun removeNetwork(server: ServerConfig, network: DockerNetwork): SshResult<String> =
        resolveBackend(server).removeNetwork(server, network)

    override fun connectContainerToNetwork(
        server: ServerConfig,
        networkIdOrName: String,
        containerIdOrName: String
    ): SshResult<String> = resolveBackend(server).connectContainerToNetwork(server, networkIdOrName, containerIdOrName)

    override fun disconnectContainerFromNetwork(
        server: ServerConfig,
        networkIdOrName: String,
        containerIdOrName: String,
        force: Boolean
    ): SshResult<String> = resolveBackend(server).disconnectContainerFromNetwork(server, networkIdOrName, containerIdOrName, force)

    override fun execInContainer(
        server: ServerConfig,
        container: DockerContainer,
        command: String
    ): SshResult<ExecOutput> = resolveBackend(server).execInContainer(server, container, command)

    override fun getContainerStats(server: ServerConfig): SshResult<List<DockerContainerStat>> =
        resolveBackend(server).getContainerStats(server)

    override fun listComposeProjects(server: ServerConfig): SshResult<List<DockerComposeProject>> =
        resolveBackend(server).listComposeProjects(server)

    override fun performComposeAction(
        server: ServerConfig,
        project: DockerComposeProject,
        action: ComposeAction
    ): SshResult<String> = resolveBackend(server).performComposeAction(server, project, action)

    override fun createContainer(server: ServerConfig, spec: DockerCreateSpec): SshResult<String> =
        resolveBackend(server).createContainer(server, spec)

    companion object {
        private val NAME_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9_.-]*$")
        private val ALLOWED_NETWORK_DRIVERS = setOf("bridge", "overlay", "macvlan", "ipvlan", "host", "none")

        fun isDockerNotFound(exitCode: Int, lowerErrorText: String): Boolean {
            if (exitCode == 127) return true
            if (exitCode != 0) {
                if (lowerErrorText.contains("command not found") ||
                    lowerErrorText.contains("docker: not found") ||
                    (lowerErrorText.contains("no such file or directory") && lowerErrorText.contains("docker"))
                ) {
                    return true
                }
            }
            return false
        }

        fun classifyDockerError(exitCode: Int, errText: String, server: ServerConfig): SshError {
            val lower = errText.lowercase()
            return when {
                isDockerNotFound(exitCode, lower) -> SshError(
                    kind = ErrorKind.DOCKER_NOT_FOUND,
                    title = "Docker Tidak Ditemukan",
                    cause = "Binary docker tidak terpasang atau tidak ada di PATH pada ${server.name}.",
                    detail = errText
                )
                lower.contains("permission denied") -> SshError(
                    kind = ErrorKind.PERMISSION_DENIED,
                    title = "Izin Docker Ditolak",
                    cause = "User '${server.username}' tidak memiliki izin mengakses Docker daemon (tambahkan ke grup docker).",
                    detail = errText
                )
                lower.contains("cannot connect to the docker daemon") ||
                    lower.contains("is the docker daemon running") ||
                    lower.contains("docker.sock") -> SshError(
                    kind = ErrorKind.DOCKER_DAEMON_UNAVAILABLE,
                    title = "Docker Daemon Tidak Aktif",
                    cause = "Layanan Docker di server '${server.name}' sedang mati atau socket tidak dapat diakses.",
                    detail = errText
                )
                else -> SshError(
                    kind = ErrorKind.UNKNOWN,
                    title = "Perintah Docker Gagal",
                    cause = "Docker mengembalikan kode keluar $exitCode.",
                    detail = errText.ifBlank { "Exit code $exitCode" }
                )
            }
        }

        fun parseDockerPsJsonLines(rawOutput: String): List<DockerContainer> {
            val result = ArrayList<DockerContainer>()
            for (line in rawOutput.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
                try {
                    val obj = JSONObject(trimmed)
                    val id = obj.optString("ID", "").trim()
                    val namesRaw = obj.optString("Names", "").trim()
                    val name = namesRaw.removePrefix("/").ifBlank { id.take(12) }
                    val image = obj.optString("Image", "-")
                    val status = obj.optString("Status", "-")
                    val state = obj.optString("State", "")
                    val ports = obj.optString("Ports", "")
                    val createdAt = obj.optString("CreatedAt", "")
                    val runningFor = obj.optString("RunningFor", "")
                    val shortId = if (id.length > 12) id.substring(0, 12) else id
                    if (id.isNotEmpty() || name.isNotEmpty()) {
                        result.add(
                            DockerContainer(
                                id = id.ifEmpty { name },
                                shortId = shortId.ifEmpty { name },
                                name = name,
                                image = image,
                                status = status,
                                state = state,
                                ports = ports,
                                createdAt = createdAt,
                                runningFor = runningFor
                            )
                        )
                    }
                } catch (_: Exception) {
                }
            }
            return result
        }

        fun parseDockerImagesJsonLines(rawOutput: String): List<DockerImage> {
            val result = ArrayList<DockerImage>()
            for (line in rawOutput.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
                try {
                    val o = JSONObject(trimmed)
                    val id = o.optString("ID", "").trim()
                    val repo = o.optString("Repository", "<none>").trim()
                    val tag = o.optString("Tag", "<none>").trim()
                    val size = o.optString("Size", "-")
                    val since = o.optString("CreatedSince", o.optString("CreatedAt", ""))
                    val shortId = id.removePrefix("sha256:").take(12)
                    result.add(
                        DockerImage(
                            id = id.ifEmpty { "$repo:$tag" },
                            shortId = shortId.ifEmpty { id.take(12) },
                            repository = repo,
                            tag = tag,
                            size = size,
                            createdSince = since
                        )
                    )
                } catch (_: Exception) {
                }
            }
            return result
        }

        fun parseDockerVolumesJsonLines(rawOutput: String): List<DockerVolume> {
            val result = ArrayList<DockerVolume>()
            for (line in rawOutput.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
                try {
                    val o = JSONObject(trimmed)
                    val name = o.optString("Name", "").trim()
                    if (name.isNotEmpty()) {
                        result.add(
                            DockerVolume(
                                name = name,
                                driver = o.optString("Driver", "local"),
                                mountpoint = o.optString("Mountpoint", ""),
                                scope = o.optString("Scope", "local")
                            )
                        )
                    }
                } catch (_: Exception) {
                }
            }
            return result
        }

        fun parseDockerNetworksJsonLines(rawOutput: String): List<DockerNetwork> {
            val result = ArrayList<DockerNetwork>()
            for (line in rawOutput.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
                try {
                    val o = JSONObject(trimmed)
                    val id = o.optString("ID", "").trim()
                    val name = o.optString("Name", "").trim()
                    if (name.isNotEmpty()) {
                        val internalRaw = o.optString("Internal", "false").trim()
                        val ipv6Raw = o.optString("IPv6", "false").trim()
                        result.add(
                            DockerNetwork(
                                id = id.ifEmpty { name },
                                shortId = id.take(12).ifEmpty { name },
                                name = name,
                                driver = o.optString("Driver", "bridge").trim().ifBlank { "bridge" },
                                scope = o.optString("Scope", "local").trim().ifBlank { "local" },
                                internal = internalRaw.equals("true", ignoreCase = true),
                                ipv6 = ipv6Raw.equals("true", ignoreCase = true)
                            )
                        )
                    }
                } catch (_: Exception) {
                }
            }
            return result
        }

        fun parseNetworkAttachedContainers(inspectJson: String): List<DockerNetworkContainerAttachment> {
            val trimmed = inspectJson.trim()
            if (trimmed.isEmpty()) return emptyList()
            val result = ArrayList<DockerNetworkContainerAttachment>()
            try {
                val rootObj = when {
                    trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0)
                    trimmed.startsWith("{") -> JSONObject(trimmed)
                    else -> null
                } ?: return emptyList()

                val containersObj = rootObj.optJSONObject("Containers") ?: return emptyList()
                val keys = containersObj.keys()
                while (keys.hasNext()) {
                    val cid = keys.next()
                    val co = containersObj.optJSONObject(cid) ?: continue
                    val name = co.optString("Name", cid.take(12)).trim()
                    val ipv4 = co.optString("IPv4Address", "").trim()
                    result.add(
                        DockerNetworkContainerAttachment(
                            containerId = cid.take(12),
                            containerName = name,
                            ipv4Address = ipv4
                        )
                    )
                }
            } catch (_: Exception) {
            }
            return result.sortedBy { it.containerName.lowercase() }
        }

        fun buildCreateNetworkCommand(spec: DockerNetworkCreateSpec): String {
            val name = spec.name.trim()
            if (name.isEmpty() || !NAME_REGEX.matches(name)) {
                throw IllegalArgumentException("Nama network wajib diisi (huruf, angka, '-', '_', '.').")
            }
            val driver = spec.driver.trim().ifBlank { "bridge" }.lowercase()
            if (driver !in ALLOWED_NETWORK_DRIVERS) {
                throw IllegalArgumentException("Driver tidak valid: '$driver'. Pilih bridge, overlay, macvlan, ipvlan, host, atau none.")
            }
            val sb = StringBuilder("docker network create --driver ").append(shellQuote(driver))
            val subnet = spec.subnet.trim()
            if (subnet.isNotEmpty()) {
                if (!subnet.contains('/') || subnet.any { it.isWhitespace() }) {
                    throw IllegalArgumentException("Format subnet harus CIDR tanpa spasi (mis. 172.28.0.0/16).")
                }
                sb.append(" --subnet ").append(shellQuote(subnet))
            }
            val gateway = spec.gateway.trim()
            if (gateway.isNotEmpty()) {
                if (gateway.any { it.isWhitespace() }) {
                    throw IllegalArgumentException("Gateway tidak boleh mengandung spasi (mis. 172.28.0.1).")
                }
                sb.append(" --gateway ").append(shellQuote(gateway))
            }
            if (spec.internal) {
                sb.append(" --internal")
            }
            sb.append(' ').append(shellQuote(name))
            return sb.toString()
        }

        fun buildNetworkConnectCommand(networkIdOrName: String, containerIdOrName: String): String {
            val net = networkIdOrName.trim()
            val ctr = containerIdOrName.trim()
            if (net.isEmpty() || net.any { it.isWhitespace() }) {
                throw IllegalArgumentException("Nama/ID network tidak valid.")
            }
            if (ctr.isEmpty() || ctr.any { it.isWhitespace() }) {
                throw IllegalArgumentException("Nama/ID container wajib diisi tanpa spasi.")
            }
            return "docker network connect ${shellQuote(net)} ${shellQuote(ctr)}"
        }

        fun buildNetworkDisconnectCommand(
            networkIdOrName: String,
            containerIdOrName: String,
            force: Boolean = false
        ): String {
            val net = networkIdOrName.trim()
            val ctr = containerIdOrName.trim()
            if (net.isEmpty() || net.any { it.isWhitespace() }) {
                throw IllegalArgumentException("Nama/ID network tidak valid.")
            }
            if (ctr.isEmpty() || ctr.any { it.isWhitespace() }) {
                throw IllegalArgumentException("Nama/ID container wajib diisi tanpa spasi.")
            }
            val flag = if (force) "-f " else ""
            return "docker network disconnect $flag${shellQuote(net)} ${shellQuote(ctr)}"
        }

        fun parseDockerStatsJsonLines(rawOutput: String): List<DockerContainerStat> {
            val result = ArrayList<DockerContainerStat>()
            for (line in rawOutput.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
                try {
                    val o = JSONObject(trimmed)
                    val id = o.optString("ID", o.optString("Container", "")).trim()
                    val name = o.optString("Name", id).trim().removePrefix("/")
                    if (name.isNotEmpty()) {
                        result.add(
                            DockerContainerStat(
                                id = id,
                                name = name,
                                cpuPerc = o.optString("CPUPerc", "0.00%"),
                                memUsage = o.optString("MemUsage", "-"),
                                memPerc = o.optString("MemPerc", "0.00%"),
                                netIO = o.optString("NetIO", "-"),
                                blockIO = o.optString("BlockIO", "-"),
                                pids = o.optString("PIDs", "-")
                            )
                        )
                    }
                } catch (_: Exception) {
                }
            }
            return result
        }

        fun parseComposeLsJson(rawOutput: String): List<DockerComposeProject> {
            val trimmed = rawOutput.trim()
            if (trimmed.isEmpty()) return emptyList()
            val result = ArrayList<DockerComposeProject>()
            if (trimmed.startsWith("[")) {
                try {
                    val arr = JSONArray(trimmed)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = o.optString("Name", "").trim()
                        if (name.isNotEmpty()) {
                            result.add(
                                DockerComposeProject(
                                    name = name,
                                    status = o.optString("Status", "-"),
                                    configFiles = o.optString("ConfigFiles", "")
                                )
                            )
                        }
                    }
                    return result
                } catch (_: Exception) {
                }
            }
            for (line in trimmed.lineSequence()) {
                val l = line.trim()
                if (!l.startsWith("{")) continue
                try {
                    val o = JSONObject(l)
                    val name = o.optString("Name", "").trim()
                    if (name.isNotEmpty()) {
                        result.add(
                            DockerComposeProject(
                                name = name,
                                status = o.optString("Status", "-"),
                                configFiles = o.optString("ConfigFiles", "")
                            )
                        )
                    }
                } catch (_: Exception) {
                }
            }
            return result
        }

        fun parseComposeFallbackLines(rawOutput: String): List<DockerComposeProject> {
            val map = LinkedHashMap<String, MutableList<Pair<String, String>>>()
            for (line in rawOutput.lineSequence()) {
                val parts = line.trim().split('|')
                if (parts.isEmpty()) continue
                val proj = parts[0].trim()
                if (proj.isEmpty()) continue
                val state = parts.getOrNull(1)?.trim().orEmpty()
                val cfg = parts.getOrNull(2)?.trim().orEmpty()
                map.getOrPut(proj) { ArrayList() }.add(state to cfg)
            }
            return map.map { (name, items) ->
                val running = items.count { it.first.equals("running", ignoreCase = true) }
                val total = items.size
                val cfg = items.firstOrNull { it.second.isNotBlank() }?.second.orEmpty()
                DockerComposeProject(
                    name = name,
                    status = "running($running/$total)",
                    configFiles = cfg
                )
            }
        }

        fun buildComposeActionCommand(project: DockerComposeProject, action: ComposeAction): String {
            val firstConfig = project.configFiles
                .split(',')
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
            val fileArg = if (!firstConfig.isNullOrBlank()) "-f ${shellQuote(firstConfig)} " else ""
            val projArg = "-p ${shellQuote(project.name)}"
            val v2 = "docker compose $fileArg$projArg ${action.commandWord}"
            val v1 = "docker-compose $fileArg$projArg ${action.commandWord}"
            return "($v2 || $v1) 2>&1"
        }

        fun buildCreateCommand(spec: DockerCreateSpec): String {
            val image = spec.image.trim()
            if (image.isEmpty() || image.any { it.isWhitespace() }) {
                throw IllegalArgumentException("Nama image wajib diisi tanpa spasi.")
            }
            val sb = StringBuilder("docker run -d")
            val name = spec.containerName.trim()
            if (name.isNotEmpty()) {
                if (!NAME_REGEX.matches(name)) {
                    throw IllegalArgumentException("Nama container hanya boleh huruf, angka, '-', '_', '.'.")
                }
                sb.append(" --name ").append(shellQuote(name))
            }
            val restart = spec.restartPolicy.trim()
            if (restart.isNotEmpty() && restart != "no") {
                sb.append(" --restart ").append(shellQuote(restart))
            }
            for (rawPort in spec.ports) {
                val p = rawPort.trim()
                if (p.isEmpty()) continue
                if (!p.contains(':')) {
                    throw IllegalArgumentException("Format port harus host:container (contoh 8080:80), ditemukan: '$p'.")
                }
                sb.append(" -p ").append(shellQuote(p))
            }
            for (rawEnv in spec.envVars) {
                val e = rawEnv.trim()
                if (e.isEmpty()) continue
                if (!e.contains('=')) {
                    throw IllegalArgumentException("Format env harus KEY=VALUE, ditemukan: '$e'.")
                }
                sb.append(" -e ").append(shellQuote(e))
            }
            sb.append(' ').append(shellQuote(image))
            return sb.toString()
        }

        fun builtInFormulas(): List<DockerFormula> = listOf(
            DockerFormula(
                id = "nginx",
                name = "Nginx Web Server",
                category = "Web",
                image = "nginx:alpine",
                defaultName = "sshku-nginx",
                defaultPorts = listOf("8080:80"),
                defaultEnv = emptyList(),
                summary = "Reverse proxy dan web server ringan berbasis Alpine Linux (port 8080 → 80)."
            ),
            DockerFormula(
                id = "redis",
                name = "Redis Cache",
                category = "Cache",
                image = "redis:7-alpine",
                defaultName = "sshku-redis",
                defaultPorts = listOf("6379:6379"),
                defaultEnv = emptyList(),
                summary = "In-memory key-value cache & message broker cepat (port 6379)."
            ),
            DockerFormula(
                id = "postgres",
                name = "PostgreSQL 16",
                category = "Database",
                image = "postgres:16-alpine",
                defaultName = "sshku-postgres",
                defaultPorts = listOf("5432:5432"),
                defaultEnv = listOf("POSTGRES_USER=app", "POSTGRES_PASSWORD=changeme_now", "POSTGRES_DB=appdb"),
                summary = "Database relasional open-source modern. Ubah POSTGRES_PASSWORD sebelum produksi."
            ),
            DockerFormula(
                id = "mariadb",
                name = "MariaDB 11",
                category = "Database",
                image = "mariadb:11",
                defaultName = "sshku-mariadb",
                defaultPorts = listOf("3306:3306"),
                defaultEnv = listOf("MARIADB_ROOT_PASSWORD=changeme_now", "MARIADB_DATABASE=appdb"),
                summary = "Drop-in replacement MySQL yang cepat dan stabil (port 3306)."
            ),
            DockerFormula(
                id = "mongo",
                name = "MongoDB 7",
                category = "Database",
                image = "mongo:7",
                defaultName = "sshku-mongo",
                defaultPorts = listOf("27017:27017"),
                defaultEnv = listOf("MONGO_INITDB_ROOT_USERNAME=admin", "MONGO_INITDB_ROOT_PASSWORD=changeme_now"),
                summary = "Database dokumen NoSQL fleksibel untuk aplikasi JSON modern."
            ),
            DockerFormula(
                id = "adminer",
                name = "Adminer DB UI",
                category = "Tools",
                image = "adminer:latest",
                defaultName = "sshku-adminer",
                defaultPorts = listOf("8088:8080"),
                defaultEnv = emptyList(),
                summary = "Antarmuka web ringan untuk mengelola PostgreSQL, MySQL/MariaDB, dan SQLite."
            ),
            DockerFormula(
                id = "uptime-kuma",
                name = "Uptime Kuma",
                category = "Monitoring",
                image = "louislam/uptime-kuma:1",
                defaultName = "sshku-uptime-kuma",
                defaultPorts = listOf("3001:3001"),
                defaultEnv = emptyList(),
                summary = "Dashboard pemantauan uptime server & HTTP self-hosted dengan notifikasi."
            ),
            DockerFormula(
                id = "gitea",
                name = "Gitea Git Server",
                category = "DevOps",
                image = "gitea/gitea:latest",
                defaultName = "sshku-gitea",
                defaultPorts = listOf("3000:3000", "2222:22"),
                defaultEnv = emptyList(),
                summary = "Server Git self-hosted ringan lengkap dengan issue tracker dan CI/CD."
            )
        )

        fun shellQuote(value: String): String {
            return "'" + value.replace("'", "'\"'\"'") + "'"
        }
    }
}
