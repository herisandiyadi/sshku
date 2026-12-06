package id.sshku.app.data

import id.sshku.app.model.AuthType
import id.sshku.app.model.QuickCommand
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.SftpBookmark
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class BackupBundle(
    val schemaVersion: Int = CURRENT_SCHEMA,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val includesSecrets: Boolean = false,
    val servers: List<ServerConfig> = emptyList(),
    val quickCommands: List<QuickCommand> = emptyList(),
    val bookmarksByServerId: Map<String, List<SftpBookmark>> = emptyMap()
) {
    companion object {
        const val CURRENT_SCHEMA = 2
    }
}

object BackupManager {

    fun exportToJson(
        servers: List<ServerConfig>,
        quickCommands: List<QuickCommand>,
        bookmarksByServerId: Map<String, List<SftpBookmark>>,
        includeSecrets: Boolean
    ): String {
        val root = JSONObject()
        root.put("app", "SSHKU")
        root.put("schemaVersion", BackupBundle.CURRENT_SCHEMA)
        root.put("exportedAtMs", System.currentTimeMillis())
        root.put("includesSecrets", includeSecrets)

        val srvArr = JSONArray()
        for (s in servers) {
            val obj = JSONObject()
            obj.put("id", s.id)
            obj.put("name", s.name)
            obj.put("groupName", s.normalizedGroup())
            obj.put("host", s.host)
            obj.put("port", s.port)
            obj.put("username", s.username)
            obj.put("authType", s.authType.key)
            if (includeSecrets) {
                obj.put("password", s.password)
                obj.put("privateKeyPem", s.privateKeyPem)
                obj.put("keyPassphrase", s.keyPassphrase)
            }
            srvArr.put(obj)
        }
        root.put("servers", srvArr)

        val qcArr = JSONArray()
        for (q in quickCommands) {
            val obj = JSONObject()
            obj.put("id", q.id)
            obj.put("label", q.label)
            obj.put("command", q.command)
            qcArr.put(obj)
        }
        root.put("quickCommands", qcArr)

        val bmObj = JSONObject()
        for ((srvId, list) in bookmarksByServerId) {
            val arr = JSONArray()
            for (b in list) {
                val bo = JSONObject()
                bo.put("id", b.id)
                bo.put("label", b.label)
                bo.put("path", b.path)
                arr.put(bo)
            }
            bmObj.put(srvId, arr)
        }
        root.put("bookmarks", bmObj)

        return root.toString(2)
    }

    fun parseFromJson(rawJson: String): BackupBundle {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Berkas backup kosong.")
        }
        val root = JSONObject(trimmed)
        val appTag = root.optString("app", "")
        if (appTag.isNotEmpty() && !appTag.equals("SSHKU", ignoreCase = true)) {
            throw IllegalArgumentException("Berkas JSON bukan backup SSHKU (app='$appTag').")
        }

        val schema = root.optInt("schemaVersion", 1)
        val exportedAt = root.optLong("exportedAtMs", 0L)
        val includesSecrets = root.optBoolean("includesSecrets", false)

        val servers = ArrayList<ServerConfig>()
        val srvArr = root.optJSONArray("servers")
        if (srvArr != null) {
            for (i in 0 until srvArr.length()) {
                val o = srvArr.optJSONObject(i) ?: continue
                val host = o.optString("host", "").trim()
                val username = o.optString("username", "").trim()
                if (host.isEmpty() || username.isEmpty()) continue
                servers.add(
                    ServerConfig(
                        id = o.optString("id", "").ifBlank { UUID.randomUUID().toString() },
                        name = o.optString("name", "").trim().ifBlank { host },
                        host = host,
                        port = o.optInt("port", 22).coerceIn(1, 65535),
                        username = username,
                        password = o.optString("password", ""),
                        groupName = o.optString("groupName", ServerConfig.DEFAULT_GROUP)
                            .trim().ifBlank { ServerConfig.DEFAULT_GROUP },
                        authType = AuthType.fromKey(o.optString("authType", AuthType.PASSWORD.key)),
                        privateKeyPem = o.optString("privateKeyPem", ""),
                        keyPassphrase = o.optString("keyPassphrase", "")
                    )
                )
            }
        }

        val quickCommands = ArrayList<QuickCommand>()
        val qcArr = root.optJSONArray("quickCommands")
        if (qcArr != null) {
            for (i in 0 until qcArr.length()) {
                val o = qcArr.optJSONObject(i) ?: continue
                val cmd = o.optString("command", "").trim()
                if (cmd.isEmpty()) continue
                quickCommands.add(
                    QuickCommand(
                        id = o.optString("id", "").ifBlank { UUID.randomUUID().toString() },
                        label = o.optString("label", "").trim().ifBlank { cmd },
                        command = cmd
                    )
                )
            }
        }

        val bookmarks = LinkedHashMap<String, List<SftpBookmark>>()
        val bmObj = root.optJSONObject("bookmarks")
        if (bmObj != null) {
            val keys = bmObj.keys()
            while (keys.hasNext()) {
                val srvId = keys.next()
                val arr = bmObj.optJSONArray(srvId) ?: continue
                val list = ArrayList<SftpBookmark>()
                for (i in 0 until arr.length()) {
                    val bo = arr.optJSONObject(i) ?: continue
                    val path = bo.optString("path", "").trim()
                    if (path.isEmpty()) continue
                    list.add(
                        SftpBookmark(
                            id = bo.optString("id", "").ifBlank { UUID.randomUUID().toString() },
                            label = bo.optString("label", "").trim().ifBlank { path },
                            path = path
                        )
                    )
                }
                if (list.isNotEmpty()) {
                    bookmarks[srvId] = list
                }
            }
        }

        if (servers.isEmpty() && quickCommands.isEmpty() && bookmarks.isEmpty()) {
            throw IllegalArgumentException("Berkas backup tidak berisi server, quick command, maupun bookmark yang valid.")
        }

        return BackupBundle(
            schemaVersion = schema,
            exportedAtMs = exportedAt,
            includesSecrets = includesSecrets,
            servers = servers,
            quickCommands = quickCommands,
            bookmarksByServerId = bookmarks
        )
    }
}
