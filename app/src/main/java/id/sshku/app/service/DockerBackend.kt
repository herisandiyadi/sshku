package id.sshku.app.service

import id.sshku.app.model.ComposeAction
import id.sshku.app.model.DockerAction
import id.sshku.app.model.DockerComposeProject
import id.sshku.app.model.DockerContainer
import id.sshku.app.model.DockerContainerStat
import id.sshku.app.model.DockerCreateSpec
import id.sshku.app.model.DockerImage
import id.sshku.app.model.DockerListResult
import id.sshku.app.model.DockerNetwork
import id.sshku.app.model.DockerNetworkCreateSpec
import id.sshku.app.model.DockerProbeResult
import id.sshku.app.model.DockerRoute
import id.sshku.app.model.DockerVolume
import id.sshku.app.model.ExecOutput
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.SshResult

/**
 * Abstraction layer for Docker management backends (equivalent to DockerService contract).
 * Allows plugging alternative transports while automatically routing to SSH fallback when
 * docker_commander_server is absent or has no publicly documented cross-language HTTP protocol.
 */
interface DockerBackend {
    val backendId: String

    fun probeConnection(server: ServerConfig): SshResult<DockerProbeResult>

    fun listContainers(server: ServerConfig): DockerListResult

    fun performAction(
        server: ServerConfig,
        container: DockerContainer,
        action: DockerAction,
        forceRemove: Boolean = false
    ): SshResult<String>

    fun getLogs(
        server: ServerConfig,
        container: DockerContainer,
        tailLines: Int = 200
    ): SshResult<String>

    fun listImages(server: ServerConfig): SshResult<List<DockerImage>>

    fun pullImage(server: ServerConfig, imageName: String): SshResult<String>

    fun removeImage(server: ServerConfig, image: DockerImage, force: Boolean = false): SshResult<String>

    fun listVolumes(server: ServerConfig): SshResult<List<DockerVolume>>

    fun inspectVolume(server: ServerConfig, volumeName: String): SshResult<String>

    fun listNetworks(server: ServerConfig): SshResult<List<DockerNetwork>>

    fun inspectNetwork(server: ServerConfig, networkIdOrName: String): SshResult<String>

    fun createNetwork(server: ServerConfig, spec: DockerNetworkCreateSpec): SshResult<String>

    fun removeNetwork(server: ServerConfig, network: DockerNetwork): SshResult<String>

    fun connectContainerToNetwork(
        server: ServerConfig,
        networkIdOrName: String,
        containerIdOrName: String
    ): SshResult<String>

    fun disconnectContainerFromNetwork(
        server: ServerConfig,
        networkIdOrName: String,
        containerIdOrName: String,
        force: Boolean = false
    ): SshResult<String>

    fun execInContainer(
        server: ServerConfig,
        container: DockerContainer,
        command: String
    ): SshResult<ExecOutput>

    fun getContainerStats(server: ServerConfig): SshResult<List<DockerContainerStat>>

    fun listComposeProjects(server: ServerConfig): SshResult<List<DockerComposeProject>>

    fun performComposeAction(
        server: ServerConfig,
        project: DockerComposeProject,
        action: ComposeAction
    ): SshResult<String>

    fun createContainer(server: ServerConfig, spec: DockerCreateSpec): SshResult<String>
}

/**
 * Pure connection probe builder & parser that detects:
 * 1. Docker CLI & Docker daemon availability via SSH.
 * 2. Presence of docker_commander_server on the host (binary, running process, or listening port 8099).
 *
 * NOTE on docker_commander_server transport:
 * docker_commander (Dart package by gmpassos) runs docker_commander_server (default TCP port 8099)
 * using an internal Dart DockerHostRemote/shelf/WebSocket protocol without a published cross-language
 * OpenAPI/REST specification. We intentionally do NOT fabricate undocumented HTTP endpoints;
 * when detected, the probe reports COMMANDER_DETECTED_SSH_ROUTE and routes operations safely via SSH.
 */
object DockerConnectionProbe {
    const val COMMANDER_DEFAULT_PORT = 8099

    fun buildProbeShellCommand(commanderPort: Int = COMMANDER_DEFAULT_PORT): String {
        val safePort = commanderPort.coerceIn(1, 65535)
        return buildString {
            append("echo \"DOCKER_BIN=$(command -v docker 2>/dev/null || true)\"; ")
            append("echo \"DOCKER_VER=$(docker --version 2>/dev/null | head -n 1 || true)\"; ")
            append("DERR=$(docker info --format '{{.ServerVersion}}' 2>&1); DRC=$?; ")
            append("if [ \$DRC -eq 0 ]; then echo \"DOCKER_DAEMON=ok\"; echo \"DOCKER_SERVER_VER=\$DERR\"; ")
            append("else echo \"DOCKER_DAEMON=err\"; echo \"DOCKER_DAEMON_ERR=$(printf '%s' \"\$DERR\" | tr '\\n' ' ' | cut -c1-200)\"; fi; ")
            append("echo \"CMD_BIN=$(command -v docker_commander_server 2>/dev/null || true)\"; ")
            append("echo \"CMD_PROC=$(pgrep -af docker_commander_server 2>/dev/null | head -n 1 || ps ax 2>/dev/null | grep '[d]ocker_commander_server' | head -n 1 || true)\"; ")
            append("echo \"CMD_PORT=$((ss -tln 2>/dev/null || netstat -tln 2>/dev/null || true) | grep -E '(:|\\.)${safePort}(\\s|$)' | head -n 1 || true)\"")
        }
    }

    fun parseProbeOutput(
        serverId: String,
        rawOutput: String,
        commanderPort: Int = COMMANDER_DEFAULT_PORT,
        nowMs: Long = System.currentTimeMillis()
    ): DockerProbeResult {
        val kv = LinkedHashMap<String, String>()
        for (line in rawOutput.lineSequence()) {
            val idx = line.indexOf('=')
            if (idx <= 0) continue
            val k = line.substring(0, idx).trim()
            val v = line.substring(idx + 1).trim()
            if (k.isNotEmpty()) kv[k] = v
        }

        val dockerBin = kv["DOCKER_BIN"].orEmpty()
        val dockerVer = kv["DOCKER_VER"].orEmpty()
        val dockerServerVer = kv["DOCKER_SERVER_VER"].orEmpty()
        val daemonStatus = kv["DOCKER_DAEMON"].orEmpty()
        val daemonErr = kv["DOCKER_DAEMON_ERR"].orEmpty()
        val cmdBin = kv["CMD_BIN"].orEmpty()
        val cmdProc = kv["CMD_PROC"].orEmpty()
        val cmdPort = kv["CMD_PORT"].orEmpty()

        val dockerAvailable = dockerBin.isNotBlank() || dockerVer.isNotBlank()
        val dockerDaemonReady = dockerAvailable && daemonStatus.equals("ok", ignoreCase = true)
        val commanderPortOpen = cmdPort.isNotBlank()
        val commanderDetected = cmdBin.isNotBlank() || cmdProc.isNotBlank() || commanderPortOpen

        val versionLabel = when {
            dockerServerVer.isNotBlank() -> "Docker Engine $dockerServerVer"
            dockerVer.isNotBlank() -> dockerVer
            else -> ""
        }

        val procInfo = buildList {
            if (cmdProc.isNotBlank()) add("proses: $cmdProc")
            if (cmdBin.isNotBlank()) add("binary: $cmdBin")
            if (commanderPortOpen) add("port $commanderPort: listening")
        }.joinToString(" | ")

        val route: DockerRoute
        val detail: String
        when {
            !dockerAvailable -> {
                route = DockerRoute.UNAVAILABLE
                detail = "Binary docker tidak ditemukan di PATH server."
            }
            !dockerDaemonReady -> {
                route = DockerRoute.UNAVAILABLE
                detail = if (daemonErr.isNotBlank()) {
                    "Docker CLI tersedia ($versionLabel), tetapi daemon tidak dapat diakses: $daemonErr"
                } else {
                    "Docker CLI tersedia ($versionLabel), tetapi Docker daemon tidak aktif atau izin ditolak."
                }
            }
            commanderDetected -> {
                route = DockerRoute.COMMANDER_DETECTED_SSH_ROUTE
                detail = "docker_commander_server terdeteksi ($procInfo). " +
                    "Karena protokol klien Dart DockerHostRemote tidak terdokumentasi publik, eksekusi tetap dirutekan melalui SSH ($versionLabel)."
            }
            else -> {
                route = DockerRoute.SSH_FALLBACK
                detail = "$versionLabel aktif via SSH; docker_commander_server tidak terdeteksi pada proses/port $commanderPort."
            }
        }

        return DockerProbeResult(
            serverId = serverId,
            route = route,
            dockerAvailable = dockerAvailable,
            dockerVersion = versionLabel,
            dockerDaemonReady = dockerDaemonReady,
            commanderDetected = commanderDetected,
            commanderPortOpen = commanderPortOpen,
            commanderPort = commanderPort,
            commanderProcessInfo = procInfo,
            detail = detail,
            probedAtMs = nowMs
        )
    }
}
