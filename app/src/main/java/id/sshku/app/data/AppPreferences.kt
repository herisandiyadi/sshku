package id.sshku.app.data

import android.content.Context
import android.content.SharedPreferences
import id.sshku.app.model.AiCommandPlan
import id.sshku.app.model.AiHistoryEntry
import id.sshku.app.model.AiProvider
import id.sshku.app.model.AiRiskLevel
import id.sshku.app.model.AuthType
import id.sshku.app.model.DockerContainer
import id.sshku.app.model.DockerContainerCache
import id.sshku.app.model.ErrorKind
import id.sshku.app.model.HostKeyRecord
import id.sshku.app.model.QuickCommand
import id.sshku.app.model.SandboxSubscription
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.SftpBookmark
import id.sshku.app.model.SshError
import id.sshku.app.model.TerminalHistoryEntry
import id.sshku.app.model.Tier
import id.sshku.app.security.CryptoBox
import id.sshku.app.security.PinHasher
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

interface HostKeyStore {
    fun getHostKey(hostPort: String): HostKeyRecord?
    fun saveHostKey(record: HostKeyRecord)
    fun removeHostKey(hostPort: String)
    fun getAllHostKeys(): List<HostKeyRecord>
}

class AppPreferences(context: Context) : HostKeyStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // ==================== SERVERS & GROUPS ====================

    fun getServers(): List<ServerConfig> {
        val raw = prefs.getString(KEY_SERVERS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val result = ArrayList<ServerConfig>(arr.length())
            var needsEncryptionMigration = false
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { UUID.randomUUID().toString() }
                val name = obj.optString("name").trim()
                val host = obj.optString("host").trim()
                val port = obj.optInt("port", 22).coerceIn(1, 65535)
                val username = obj.optString("username").trim()
                val rawPass = obj.optString("password", "")
                val rawKey = obj.optString("privateKeyPem", "")
                val rawPhrase = obj.optString("keyPassphrase", "")
                if (rawPass.isNotEmpty() && !CryptoBox.isEncrypted(rawPass)) {
                    needsEncryptionMigration = true
                }
                val password = CryptoBox.decrypt(rawPass)
                val privateKeyPem = CryptoBox.decrypt(rawKey)
                val keyPassphrase = CryptoBox.decrypt(rawPhrase)
                val groupName = obj.optString("groupName", ServerConfig.DEFAULT_GROUP)
                    .trim().ifBlank { ServerConfig.DEFAULT_GROUP }
                val authType = AuthType.fromKey(obj.optString("authType", AuthType.PASSWORD.key))
                if (host.isNotBlank() && username.isNotBlank()) {
                    result.add(
                        ServerConfig(
                            id = id,
                            name = name.ifBlank { host },
                            host = host,
                            port = port,
                            username = username,
                            password = password,
                            groupName = groupName,
                            authType = authType,
                            privateKeyPem = privateKeyPem,
                            keyPassphrase = keyPassphrase
                        )
                    )
                }
            }
            if (needsEncryptionMigration && result.isNotEmpty()) {
                persistServers(result)
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getServerGroups(): List<String> {
        val set = LinkedHashSet<String>()
        for (s in getServers()) {
            set.add(s.normalizedGroup())
        }
        return set.toList().sorted()
    }

    fun saveServer(server: ServerConfig): ServerConfig {
        val normalized = server.copy(
            id = server.id.ifBlank { UUID.randomUUID().toString() },
            name = server.name.trim().ifBlank { server.host.trim() },
            host = server.host.trim(),
            port = server.port.coerceIn(1, 65535),
            username = server.username.trim(),
            groupName = server.normalizedGroup()
        )
        val current = getServers().toMutableList()
        val existingIdx = current.indexOfFirst { it.id == normalized.id }
        if (existingIdx >= 0) {
            current[existingIdx] = normalized
        } else {
            current.add(normalized)
        }
        persistServers(current)
        if (getSelectedServerId() == null) {
            setSelectedServerId(normalized.id)
        }
        return normalized
    }

    fun deleteServer(serverId: String) {
        val updated = getServers().filterNot { it.id == serverId }
        persistServers(updated)
        if (getSelectedServerId() == serverId) {
            setSelectedServerId(updated.firstOrNull()?.id)
        }
    }

    fun getServerIndex(serverId: String?): Int {
        if (serverId == null) return -1
        return getServers().indexOfFirst { it.id == serverId }
    }

    fun getSelectedServerId(): String? = prefs.getString(KEY_SELECTED_SERVER_ID, null)

    fun setSelectedServerId(serverId: String?) {
        prefs.edit().putString(KEY_SELECTED_SERVER_ID, serverId).apply()
    }

    fun getSelectedServer(): ServerConfig? {
        val servers = getServers()
        if (servers.isEmpty()) return null
        val selectedId = getSelectedServerId()
        return servers.firstOrNull { it.id == selectedId } ?: servers.first()
    }

    private fun persistServers(servers: List<ServerConfig>) {
        val arr = JSONArray()
        for (s in servers) {
            val obj = JSONObject()
            obj.put("id", s.id)
            obj.put("name", s.name)
            obj.put("groupName", s.normalizedGroup())
            obj.put("host", s.host)
            obj.put("port", s.port)
            obj.put("username", s.username)
            obj.put("authType", s.authType.key)
            obj.put("password", CryptoBox.encrypt(s.password))
            obj.put("privateKeyPem", CryptoBox.encrypt(s.privateKeyPem))
            obj.put("keyPassphrase", CryptoBox.encrypt(s.keyPassphrase))
            arr.put(obj)
        }
        prefs.edit().putString(KEY_SERVERS, arr.toString()).apply()
    }

    // ==================== TIER & SANDBOX BILLING ====================

    fun getTier(): Tier {
        return Tier.fromKey(prefs.getString(KEY_TIER, Tier.FREE.key))
    }

    fun setTier(tier: Tier) {
        prefs.edit().putString(KEY_TIER, tier.key).apply()
    }

    fun getSandboxSubscription(): SandboxSubscription {
        val active = getTier()
        val purchased = Tier.fromKey(prefs.getString(KEY_SANDBOX_PURCHASED_TIER, Tier.FREE.key))
        val receipt = prefs.getString(KEY_SANDBOX_RECEIPT, "") ?: ""
        val at = prefs.getLong(KEY_SANDBOX_PURCHASED_AT, 0L)
        return SandboxSubscription(active, purchased, receipt, at)
    }

    fun purchaseSandboxTier(tier: Tier): SandboxSubscription {
        val receipt = "SBX-${tier.key.uppercase()}-${UUID.randomUUID().toString().take(8).uppercase()}"
        val now = System.currentTimeMillis()
        prefs.edit()
            .putString(KEY_TIER, tier.key)
            .putString(KEY_SANDBOX_PURCHASED_TIER, tier.key)
            .putString(KEY_SANDBOX_RECEIPT, receipt)
            .putLong(KEY_SANDBOX_PURCHASED_AT, now)
            .apply()
        return SandboxSubscription(tier, tier, receipt, now)
    }

    fun restoreSandboxPurchase(): Tier? {
        val purchased = Tier.fromKey(prefs.getString(KEY_SANDBOX_PURCHASED_TIER, Tier.FREE.key))
        val receipt = prefs.getString(KEY_SANDBOX_RECEIPT, "") ?: ""
        if (purchased == Tier.FREE || receipt.isBlank()) return null
        setTier(purchased)
        return purchased
    }

    // ==================== HOST KEYS (TOFU) ====================

    override fun getHostKey(hostPort: String): HostKeyRecord? {
        return getAllHostKeys().firstOrNull { it.hostPort.equals(hostPort, ignoreCase = true) }
    }

    override fun saveHostKey(record: HostKeyRecord) {
        val current = getAllHostKeys().filterNot {
            it.hostPort.equals(record.hostPort, ignoreCase = true)
        }.toMutableList()
        current.add(record)
        persistHostKeys(current)
    }

    override fun removeHostKey(hostPort: String) {
        val updated = getAllHostKeys().filterNot {
            it.hostPort.equals(hostPort, ignoreCase = true)
        }
        persistHostKeys(updated)
    }

    override fun getAllHostKeys(): List<HostKeyRecord> {
        val raw = prefs.getString(KEY_HOST_KEYS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<HostKeyRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val hp = o.optString("hostPort", "")
                val fp = o.optString("fingerprintSha256", "")
                if (hp.isNotBlank() && fp.isNotBlank()) {
                    list.add(
                        HostKeyRecord(
                            hostPort = hp,
                            keyType = o.optString("keyType", "ssh"),
                            fingerprintSha256 = fp,
                            firstSeenMs = o.optLong("firstSeenMs", 0L)
                        )
                    )
                }
            }
            list.sortedBy { it.hostPort }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persistHostKeys(keys: List<HostKeyRecord>) {
        val arr = JSONArray()
        for (k in keys) {
            val o = JSONObject()
            o.put("hostPort", k.hostPort)
            o.put("keyType", k.keyType)
            o.put("fingerprintSha256", k.fingerprintSha256)
            o.put("firstSeenMs", k.firstSeenMs)
            arr.put(o)
        }
        prefs.edit().putString(KEY_HOST_KEYS, arr.toString()).apply()
    }

    // ==================== PERSISTENT TERMINAL HISTORY ====================

    fun getTerminalHistory(): List<TerminalHistoryEntry> {
        val raw = prefs.getString(KEY_TERMINAL_HISTORY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<TerminalHistoryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val errObj = o.optJSONObject("error")
                val err = if (errObj != null) {
                    SshError(
                        kind = try {
                            ErrorKind.valueOf(errObj.optString("kind", ErrorKind.UNKNOWN.name))
                        } catch (_: Exception) {
                            ErrorKind.UNKNOWN
                        },
                        title = errObj.optString("title", "Error"),
                        cause = errObj.optString("cause", ""),
                        detail = errObj.optString("detail", "")
                    )
                } else null
                list.add(
                    TerminalHistoryEntry(
                        timestampMs = o.optLong("timestampMs", 0L),
                        serverId = o.optString("serverId", ""),
                        serverName = o.optString("serverName", ""),
                        command = o.optString("command", ""),
                        stdout = o.optString("stdout", ""),
                        stderr = o.optString("stderr", ""),
                        exitCode = if (o.has("exitCode") && !o.isNull("exitCode")) o.optInt("exitCode") else null,
                        error = err
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addTerminalHistoryEntry(entry: TerminalHistoryEntry) {
        val list = getTerminalHistory().toMutableList()
        list.add(
            0,
            entry.copy(
                stdout = entry.stdout.take(MAX_HISTORY_OUTPUT_CHARS),
                stderr = entry.stderr.take(MAX_HISTORY_OUTPUT_CHARS)
            )
        )
        val trimmed = list.take(MAX_TERMINAL_HISTORY)
        persistTerminalHistory(trimmed)
    }

    fun clearTerminalHistory() {
        prefs.edit().remove(KEY_TERMINAL_HISTORY).apply()
    }

    private fun persistTerminalHistory(entries: List<TerminalHistoryEntry>) {
        val arr = JSONArray()
        for (e in entries) {
            val o = JSONObject()
            o.put("timestampMs", e.timestampMs)
            o.put("serverId", e.serverId)
            o.put("serverName", e.serverName)
            o.put("command", e.command)
            o.put("stdout", e.stdout)
            o.put("stderr", e.stderr)
            if (e.exitCode != null) o.put("exitCode", e.exitCode)
            if (e.error != null) {
                val eo = JSONObject()
                eo.put("kind", e.error.kind.name)
                eo.put("title", e.error.title)
                eo.put("cause", e.error.cause)
                eo.put("detail", e.error.detail)
                o.put("error", eo)
            }
            arr.put(o)
        }
        prefs.edit().putString(KEY_TERMINAL_HISTORY, arr.toString()).apply()
    }

    // ==================== SAVED QUICK COMMANDS ====================

    fun getQuickCommands(): List<QuickCommand> {
        val raw = prefs.getString(KEY_QUICK_COMMANDS, null)
        if (raw == null) {
            val defaults = defaultQuickCommands()
            persistQuickCommands(defaults)
            return defaults
        }
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<QuickCommand>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val cmd = o.optString("command", "").trim()
                if (cmd.isNotEmpty()) {
                    list.add(
                        QuickCommand(
                            id = o.optString("id", "").ifBlank { UUID.randomUUID().toString() },
                            label = o.optString("label", "").trim().ifBlank { cmd },
                            command = cmd
                        )
                    )
                }
            }
            list
        } catch (_: Exception) {
            defaultQuickCommands()
        }
    }

    fun saveQuickCommand(item: QuickCommand) {
        val normalized = item.copy(
            id = item.id.ifBlank { UUID.randomUUID().toString() },
            label = item.label.trim().ifBlank { item.command.trim() },
            command = item.command.trim()
        )
        if (normalized.command.isEmpty()) return
        val list = getQuickCommands().toMutableList()
        val idx = list.indexOfFirst { it.id == normalized.id }
        if (idx >= 0) list[idx] = normalized else list.add(normalized)
        persistQuickCommands(list)
    }

    fun deleteQuickCommand(id: String) {
        val updated = getQuickCommands().filterNot { it.id == id }
        persistQuickCommands(updated)
    }

    private fun persistQuickCommands(commands: List<QuickCommand>) {
        val arr = JSONArray()
        for (c in commands) {
            val o = JSONObject()
            o.put("id", c.id)
            o.put("label", c.label)
            o.put("command", c.command)
            arr.put(o)
        }
        prefs.edit().putString(KEY_QUICK_COMMANDS, arr.toString()).apply()
    }

    private fun defaultQuickCommands(): List<QuickCommand> = listOf(
        QuickCommand("qc_uname", "uname -a", "uname -a"),
        QuickCommand("qc_uptime", "uptime", "uptime"),
        QuickCommand("qc_df", "Disk (df -h)", "df -h"),
        QuickCommand("qc_mem", "RAM (free -m)", "free -m"),
        QuickCommand("qc_docker", "docker ps", "docker ps"),
        QuickCommand("qc_ports", "Ports (ss)", "ss -tulpn")
    )

    // ==================== SFTP BOOKMARKS ====================

    fun getBookmarks(serverId: String): List<SftpBookmark> {
        return getAllBookmarks()[serverId].orEmpty()
    }

    fun getAllBookmarks(): Map<String, List<SftpBookmark>> {
        val raw = prefs.getString(KEY_SFTP_BOOKMARKS, null) ?: return emptyMap()
        return try {
            val root = JSONObject(raw)
            val result = LinkedHashMap<String, List<SftpBookmark>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val sid = keys.next()
                val arr = root.optJSONArray(sid) ?: continue
                val list = ArrayList<SftpBookmark>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val path = o.optString("path", "").trim()
                    if (path.isNotEmpty()) {
                        list.add(
                            SftpBookmark(
                                id = o.optString("id", "").ifBlank { UUID.randomUUID().toString() },
                                label = o.optString("label", "").trim().ifBlank { path },
                                path = path
                            )
                        )
                    }
                }
                result[sid] = list
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun addBookmark(serverId: String, label: String, path: String) {
        val map = getAllBookmarks().toMutableMap()
        val list = map[serverId].orEmpty().filterNot { it.path == path }.toMutableList()
        list.add(
            SftpBookmark(
                id = UUID.randomUUID().toString(),
                label = label.trim().ifBlank { path },
                path = path
            )
        )
        map[serverId] = list
        persistBookmarks(map)
    }

    fun removeBookmark(serverId: String, bookmarkId: String) {
        val map = getAllBookmarks().toMutableMap()
        map[serverId] = map[serverId].orEmpty().filterNot { it.id == bookmarkId }
        persistBookmarks(map)
    }

    private fun persistBookmarks(map: Map<String, List<SftpBookmark>>) {
        val root = JSONObject()
        for ((sid, list) in map) {
            val arr = JSONArray()
            for (b in list) {
                val o = JSONObject()
                o.put("id", b.id)
                o.put("label", b.label)
                o.put("path", b.path)
                arr.put(o)
            }
            root.put(sid, arr)
        }
        prefs.edit().putString(KEY_SFTP_BOOKMARKS, root.toString()).apply()
    }

    // ==================== DOCKER CONTAINER CACHE ====================

    fun getDockerCache(serverId: String): DockerContainerCache? {
        val raw = prefs.getString(KEY_DOCKER_CACHE_PREFIX + serverId, null) ?: return null
        return try {
            val root = JSONObject(raw)
            val savedAt = root.optLong("savedAtMs", 0L)
            val arr = root.optJSONArray("containers") ?: return null
            val list = ArrayList<DockerContainer>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    DockerContainer(
                        id = o.optString("id", ""),
                        shortId = o.optString("shortId", ""),
                        name = o.optString("name", ""),
                        image = o.optString("image", ""),
                        status = o.optString("status", ""),
                        state = o.optString("state", ""),
                        ports = o.optString("ports", ""),
                        createdAt = o.optString("createdAt", ""),
                        runningFor = o.optString("runningFor", "")
                    )
                )
            }
            DockerContainerCache(serverId, savedAt, list)
        } catch (_: Exception) {
            null
        }
    }

    fun saveDockerCache(serverId: String, containers: List<DockerContainer>) {
        val root = JSONObject()
        root.put("savedAtMs", System.currentTimeMillis())
        val arr = JSONArray()
        for (c in containers) {
            val o = JSONObject()
            o.put("id", c.id)
            o.put("shortId", c.shortId)
            o.put("name", c.name)
            o.put("image", c.image)
            o.put("status", c.status)
            o.put("state", c.state)
            o.put("ports", c.ports)
            o.put("createdAt", c.createdAt)
            o.put("runningFor", c.runningFor)
            arr.put(o)
        }
        root.put("containers", arr)
        prefs.edit().putString(KEY_DOCKER_CACHE_PREFIX + serverId, root.toString()).apply()
    }

    // ==================== AI AGENT (BYOK) ====================

    fun getAiProvider(): AiProvider {
        return AiProvider.fromKey(prefs.getString(KEY_AI_PROVIDER, AiProvider.OPENAI.key))
    }

    fun setAiProvider(provider: AiProvider) {
        prefs.edit().putString(KEY_AI_PROVIDER, provider.key).apply()
    }

    fun getAiModel(provider: AiProvider): String {
        return prefs.getString(KEY_AI_MODEL_PREFIX + provider.key, null)
            ?.trim()
            ?.ifBlank { provider.defaultModel }
            ?: provider.defaultModel
    }

    fun setAiModel(provider: AiProvider, model: String) {
        prefs.edit().putString(KEY_AI_MODEL_PREFIX + provider.key, model.trim()).apply()
    }

    fun getAiApiKey(provider: AiProvider): String {
        val stored = prefs.getString(KEY_AI_KEY_PREFIX + provider.key, null)
        return CryptoBox.decrypt(stored).trim()
    }

    fun hasAiApiKey(provider: AiProvider): Boolean = getAiApiKey(provider).isNotBlank()

    fun setAiApiKey(provider: AiProvider, apiKey: String) {
        val clean = apiKey.trim()
        if (clean.isEmpty()) {
            prefs.edit().remove(KEY_AI_KEY_PREFIX + provider.key).apply()
        } else {
            prefs.edit().putString(KEY_AI_KEY_PREFIX + provider.key, CryptoBox.encrypt(clean)).apply()
        }
    }

    fun getAiCustomBaseUrl(): String {
        return prefs.getString(KEY_AI_CUSTOM_BASE_URL, "")?.trim() ?: ""
    }

    fun setAiCustomBaseUrl(baseUrl: String) {
        val clean = baseUrl.trim()
        if (clean.isEmpty()) {
            prefs.edit().remove(KEY_AI_CUSTOM_BASE_URL).apply()
        } else {
            prefs.edit().putString(KEY_AI_CUSTOM_BASE_URL, clean).apply()
        }
    }

    private fun activeAiApiKeys(): List<String> {
        return AiProvider.values().mapNotNull { p ->
            getAiApiKey(p).takeIf { it.isNotBlank() }
        }
    }

    fun getAiHistory(): List<AiHistoryEntry> {
        val raw = prefs.getString(KEY_AI_HISTORY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<AiHistoryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val risk = try {
                    AiRiskLevel.valueOf(o.optString("riskLevel", AiRiskLevel.CAUTION.name))
                } catch (_: Exception) {
                    AiRiskLevel.CAUTION
                }
                list.add(
                    AiHistoryEntry(
                        timestampMs = o.optLong("timestampMs", 0L),
                        serverId = o.optString("serverId", ""),
                        serverName = o.optString("serverName", ""),
                        provider = o.optString("provider", ""),
                        prompt = o.optString("prompt", ""),
                        command = o.optString("command", ""),
                        riskLevel = risk,
                        blocked = o.optBoolean("blocked", false),
                        executed = o.optBoolean("executed", false),
                        exitCode = if (o.has("exitCode") && !o.isNull("exitCode")) o.optInt("exitCode") else null,
                        outputPreview = o.optString("outputPreview", "")
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addAiHistoryEntry(entry: AiHistoryEntry) {
        val activeKeys = activeAiApiKeys()
        val sanitizedEntry = entry.copy(
            prompt = AiTaskCodec.scrubSecrets(entry.prompt, activeKeys),
            command = AiTaskCodec.scrubSecrets(entry.command, activeKeys),
            outputPreview = AiTaskCodec.scrubSecrets(entry.outputPreview, activeKeys).take(1500)
        )
        val list = getAiHistory().toMutableList()
        list.add(0, sanitizedEntry)
        val trimmed = list.take(MAX_AI_HISTORY)
        val arr = JSONArray()
        for (e in trimmed) {
            val o = JSONObject()
            o.put("timestampMs", e.timestampMs)
            o.put("serverId", e.serverId)
            o.put("serverName", e.serverName)
            o.put("provider", e.provider)
            o.put("prompt", e.prompt)
            o.put("command", e.command)
            o.put("riskLevel", e.riskLevel.name)
            o.put("blocked", e.blocked)
            o.put("executed", e.executed)
            if (e.exitCode != null) o.put("exitCode", e.exitCode)
            o.put("outputPreview", e.outputPreview)
            arr.put(o)
        }
        prefs.edit().putString(KEY_AI_HISTORY, arr.toString()).apply()
    }

    fun clearAiHistory() {
        prefs.edit().remove(KEY_AI_HISTORY).apply()
    }

    // ==================== PERSISTENT AI TASK LIST & DETAIL (NO API KEYS) ====================

    fun getAiTasks(): List<AiCommandPlan> {
        return AiTaskCodec.fromJson(prefs.getString(KEY_AI_TASKS, null))
    }

    fun getAiTaskById(taskId: String): AiCommandPlan? {
        return getAiTasks().firstOrNull { it.id == taskId }
    }

    fun upsertAiTask(task: AiCommandPlan) {
        val activeKeys = activeAiApiKeys()
        val cleanTask = AiTaskCodec.sanitizePlan(task, activeKeys)
        val current = getAiTasks().filterNot { it.id == cleanTask.id }.toMutableList()
        current.add(0, cleanTask)
        val trimmed = current.take(MAX_AI_TASKS)
        prefs.edit().putString(KEY_AI_TASKS, AiTaskCodec.toJson(trimmed, activeKeys)).apply()
    }

    fun deleteAiTask(taskId: String) {
        val updated = getAiTasks().filterNot { it.id == taskId }
        prefs.edit().putString(KEY_AI_TASKS, AiTaskCodec.toJson(updated)).apply()
    }

    fun clearAiTasks() {
        prefs.edit().remove(KEY_AI_TASKS).apply()
    }

    // ==================== APP LOCK (LOCAL PIN) ====================

    fun isPinEnabled(): Boolean {
        val enabled = prefs.getBoolean(KEY_PIN_ENABLED, false)
        val hash = prefs.getString(KEY_PIN_HASH, "") ?: ""
        val salt = prefs.getString(KEY_PIN_SALT, "") ?: ""
        return enabled && hash.isNotBlank() && salt.isNotBlank()
    }

    fun setPin(pin: String): Boolean {
        if (!PinHasher.isValidPin(pin)) return false
        val salt = PinHasher.generateSalt()
        val hash = PinHasher.hashPin(pin, salt)
        prefs.edit()
            .putBoolean(KEY_PIN_ENABLED, true)
            .putString(KEY_PIN_SALT, salt)
            .putString(KEY_PIN_HASH, hash)
            .apply()
        return true
    }

    fun verifyPin(pin: String): Boolean {
        val salt = prefs.getString(KEY_PIN_SALT, "") ?: ""
        val hash = prefs.getString(KEY_PIN_HASH, "") ?: ""
        return PinHasher.verifyPin(pin, salt, hash)
    }

    fun disablePin() {
        prefs.edit()
            .putBoolean(KEY_PIN_ENABLED, false)
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .apply()
    }

    // ==================== BACKUP / RESTORE ====================

    fun applyBackup(bundle: BackupBundle, replaceExisting: Boolean) {
        if (replaceExisting) {
            persistServers(bundle.servers)
            setSelectedServerId(bundle.servers.firstOrNull()?.id)
            if (bundle.quickCommands.isNotEmpty()) {
                persistQuickCommands(bundle.quickCommands)
            }
            persistBookmarks(bundle.bookmarksByServerId)
        } else {
            // Merge servers by id (preserve existing secrets if incoming backup omitted secrets)
            val existingById = getServers().associateBy { it.id }.toMutableMap()
            for (incoming in bundle.servers) {
                val prev = existingById[incoming.id]
                val merged = if (prev != null && !bundle.includesSecrets) {
                    incoming.copy(
                        password = incoming.password.ifEmpty { prev.password },
                        privateKeyPem = incoming.privateKeyPem.ifEmpty { prev.privateKeyPem },
                        keyPassphrase = incoming.keyPassphrase.ifEmpty { prev.keyPassphrase }
                    )
                } else {
                    incoming
                }
                existingById[merged.id] = merged
            }
            val mergedServers = existingById.values.toList()
            persistServers(mergedServers)
            if (getSelectedServerId() == null) {
                setSelectedServerId(mergedServers.firstOrNull()?.id)
            }

            // Merge quick commands
            val existingQc = getQuickCommands().associateBy { it.command }.toMutableMap()
            for (q in bundle.quickCommands) {
                existingQc[q.command] = q
            }
            persistQuickCommands(existingQc.values.toList())

            // Merge bookmarks
            val bmMap = getAllBookmarks().toMutableMap()
            for ((sid, incomingBms) in bundle.bookmarksByServerId) {
                val cur = bmMap[sid].orEmpty().associateBy { it.path }.toMutableMap()
                for (b in incomingBms) {
                    cur[b.path] = b
                }
                bmMap[sid] = cur.values.toList()
            }
            persistBookmarks(bmMap)
        }
    }

    companion object {
        private const val PREFS_NAME = "sshku_local_prefs"
        private const val KEY_SERVERS = "servers_json"
        private const val KEY_SELECTED_SERVER_ID = "selected_server_id"
        private const val KEY_TIER = "local_tier"
        private const val KEY_SANDBOX_PURCHASED_TIER = "sandbox_purchased_tier"
        private const val KEY_SANDBOX_RECEIPT = "sandbox_receipt"
        private const val KEY_SANDBOX_PURCHASED_AT = "sandbox_purchased_at"
        private const val KEY_HOST_KEYS = "host_keys_json"
        private const val KEY_TERMINAL_HISTORY = "terminal_history_json"
        private const val KEY_QUICK_COMMANDS = "quick_commands_json"
        private const val KEY_SFTP_BOOKMARKS = "sftp_bookmarks_json"
        private const val KEY_DOCKER_CACHE_PREFIX = "docker_cache_"
        private const val KEY_AI_PROVIDER = "ai_provider"
        private const val KEY_AI_MODEL_PREFIX = "ai_model_"
        private const val KEY_AI_KEY_PREFIX = "ai_api_key_"
        private const val KEY_AI_CUSTOM_BASE_URL = "ai_custom_base_url"
        private const val KEY_AI_HISTORY = "ai_history_json"
        private const val KEY_AI_TASKS = "ai_tasks_json"
        private const val KEY_PIN_ENABLED = "pin_lock_enabled"
        private const val KEY_PIN_SALT = "pin_lock_salt"
        private const val KEY_PIN_HASH = "pin_lock_hash"

        private const val MAX_TERMINAL_HISTORY = 100
        private const val MAX_HISTORY_OUTPUT_CHARS = 4096
        private const val MAX_AI_HISTORY = 60
        private const val MAX_AI_TASKS = 60
    }
}
