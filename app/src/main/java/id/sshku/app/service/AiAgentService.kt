package id.sshku.app.service

import id.sshku.app.model.AiCommandPlan
import id.sshku.app.model.AiCommandProposal
import id.sshku.app.model.AiConnectionTestResult
import id.sshku.app.model.AiProvider
import id.sshku.app.model.ErrorKind
import id.sshku.app.model.ExecOutput
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.SshError
import id.sshku.app.model.SshResult
import id.sshku.app.ssh.AbortSignal
import id.sshku.app.ssh.SshClientManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

data class AiHttpTestSpec(
    val method: String,
    val url: String,
    val headers: Map<String, String>
)

data class AiHttpResponse(
    val statusCode: Int,
    val body: String
)

interface AiHttpTransport {
    fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        signal: AbortSignal
    ): AiHttpResponse
}

class DefaultAiHttpTransport : AiHttpTransport {
    override fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        signal: AbortSignal
    ): AiHttpResponse {
        val parsedUrl = validateTransportUrl(url)
        var conn: HttpURLConnection? = null
        return try {
            conn = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                for ((k, v) in headers) {
                    setRequestProperty(k, v)
                }
            }
            val connRef = conn
            signal.attachHook {
                try {
                    connRef.disconnect()
                } catch (_: Throwable) {
                }
            }
            if (body != null) {
                OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                    writer.write(body)
                    writer.flush()
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val responseText = if (stream != null) {
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }
            AiHttpResponse(statusCode = code, body = responseText)
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        fun validateTransportUrl(urlString: String): URL {
            val url = URL(urlString)
            val protocol = url.protocol.lowercase()
            val host = (url.host ?: "").trim()
            if (protocol != "https" && protocol != "http") {
                throw SecurityException("Skema URL '$protocol' ditolak. Hanya HTTPS atau HTTP yang diizinkan.")
            }
            if (host.isEmpty()) {
                throw SecurityException("Nama host pada URL tidak valid.")
            }
            return url
        }
    }
}

data class CustomBaseUrlValidation(
    val isValid: Boolean,
    val normalizedBaseUrl: String = "",
    val chatCompletionsUrl: String = "",
    val modelsUrl: String = "",
    val hostDisplay: String = "",
    val isCleartextHttp: Boolean = false,
    val isLocalHttp: Boolean = false,
    val warningMessage: String = "",
    val errorMessage: String = ""
)

data class CustomModelValidation(
    val isValid: Boolean,
    val normalizedModel: String = "",
    val errorMessage: String = ""
)

/**
 * BYOK AI Agent service supporting OpenAI, Google Gemini, Anthropic Claude,
 * and Custom (OpenAI-compatible) endpoints.
 * - API keys are NEVER logged, embedded in URLs, or saved into history/tasks.
 * - Built-in providers (OpenAI, Gemini, Claude) strictly use HTTPS; Custom provider supports
 *   both HTTPS (recommended) and HTTP for any host with explicit cleartext warnings.
 * - Supports provider Test Connection, multi-step sequential command plan generation,
 *   per-step blocklist verification, and max 1 background task per server with live Abort.
 */
class AiAgentService(
    private val ssh: SshClientManager,
    private val httpTransport: AiHttpTransport = DefaultAiHttpTransport()
) {

    private val activeTasksByServer = ConcurrentHashMap<String, AbortSignal>()

    fun isTaskRunning(serverId: String): Boolean = activeTasksByServer.containsKey(serverId)

    fun abortTask(serverId: String): Boolean {
        val signal = activeTasksByServer.remove(serverId) ?: return false
        signal.abort()
        return true
    }

    fun abortAll() {
        for (key in activeTasksByServer.keys.toList()) {
            abortTask(key)
        }
    }

    /**
     * Lightweight connectivity & authentication check per provider.
     * Passes API key strictly via HTTP header (optional for Custom) and sanitizes every
     * response/exception so the API key can never leak into UI output or logs.
     */
    fun testConnection(
        provider: AiProvider,
        model: String,
        apiKey: String,
        customBaseUrl: String = ""
    ): AiConnectionTestResult {
        val startMs = System.currentTimeMillis()
        val cleanKey = apiKey.trim()
        var customUrlCheck: CustomBaseUrlValidation? = null

        val cleanModel = if (provider == AiProvider.CUSTOM) {
            val urlCheck = validateAndNormalizeCustomBaseUrl(customBaseUrl)
            if (!urlCheck.isValid) {
                return AiConnectionTestResult(
                    provider = provider,
                    model = model.trim(),
                    success = false,
                    latencyMs = 0L,
                    message = "Base URL Custom tidak valid.",
                    detail = urlCheck.errorMessage
                )
            }
            val modelCheck = validateCustomModel(model)
            if (!modelCheck.isValid) {
                return AiConnectionTestResult(
                    provider = provider,
                    model = "",
                    success = false,
                    latencyMs = 0L,
                    message = "Nama model Custom belum diatur.",
                    detail = modelCheck.errorMessage
                )
            }
            customUrlCheck = urlCheck
            modelCheck.normalizedModel
        } else {
            val m = model.trim().ifBlank { provider.defaultModel }
            if (cleanKey.isEmpty()) {
                return AiConnectionTestResult(
                    provider = provider,
                    model = m,
                    success = false,
                    latencyMs = 0L,
                    message = "API Key ${provider.label} masih kosong.",
                    detail = "Masukkan API key terlebih dahulu lalu simpan sebelum menguji koneksi."
                )
            }
            m
        }

        val spec = buildTestConnectionSpec(provider, cleanModel, cleanKey, customUrlCheck?.normalizedBaseUrl ?: customBaseUrl)
        val endpointLabel = customUrlCheck?.hostDisplay?.ifBlank { provider.endpointHint } ?: provider.endpointHint
        val signal = AbortSignal()
        return try {
            val resp = httpTransport.execute(
                method = spec.method,
                url = spec.url,
                headers = spec.headers,
                body = null,
                connectTimeoutMs = 12_000,
                readTimeoutMs = 15_000,
                signal = signal
            )
            val code = resp.statusCode
            val safeBody = sanitizeSecret(resp.body, cleanKey)
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)

            if (code in 200..299) {
                val baseNotice = verifyModelInTestResponse(provider, cleanModel, safeBody, hasApiKey = cleanKey.isNotEmpty())
                val detail = if (customUrlCheck?.isCleartextHttp == true) {
                    "$baseNotice\n${customUrlCheck.warningMessage}"
                } else {
                    baseNotice
                }
                AiConnectionTestResult(
                    provider = provider,
                    model = cleanModel,
                    success = true,
                    latencyMs = elapsed,
                    httpStatus = code,
                    message = "Koneksi ${provider.label} berhasil (HTTP $code, ${elapsed} ms).",
                    detail = detail
                )
            } else {
                val mapped = mapHttpError(code, safeBody, provider)
                val fullDetail = if (mapped.detail.isNotBlank()) {
                    "${mapped.cause}\nDetail: ${mapped.detail}"
                } else {
                    mapped.cause
                }
                AiConnectionTestResult(
                    provider = provider,
                    model = cleanModel,
                    success = false,
                    latencyMs = elapsed,
                    httpStatus = code,
                    message = mapped.title,
                    detail = fullDetail
                )
            }
        } catch (t: Throwable) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val mappedErr = mapNetworkException(t, provider, endpointLabel, cleanKey)
            val fullDetail = if (mappedErr.detail.isNotBlank() && mappedErr.detail != mappedErr.cause) {
                "${mappedErr.cause} (${mappedErr.detail})"
            } else {
                mappedErr.cause
            }
            AiConnectionTestResult(
                provider = provider,
                model = cleanModel,
                success = false,
                latencyMs = elapsed,
                message = mappedErr.title,
                detail = fullDetail
            )
        } finally {
            signal.abort()
        }
    }

    /**
     * Generates a sequential multi-step (1..6 steps) command plan from natural language.
     * NEVER executes any step automatically — every step is assessed by AiCommandSafety and requires
     * explicit preview + confirmation before running.
     */
    fun generateCommandPlan(
        server: ServerConfig,
        provider: AiProvider,
        model: String,
        apiKey: String,
        naturalPrompt: String,
        customBaseUrl: String = ""
    ): SshResult<AiCommandPlan> {
        val cleanPrompt = naturalPrompt.trim()
        if (cleanPrompt.isEmpty()) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Prompt Kosong",
                    cause = "Tuliskan instruksi dalam bahasa alami (mis. 'cek penggunaan disk, RAM, dan status docker')."
                )
            )
        }

        val cleanKey = apiKey.trim()
        var customUrlCheck: CustomBaseUrlValidation? = null
        val cleanModel = if (provider == AiProvider.CUSTOM) {
            val urlCheck = validateAndNormalizeCustomBaseUrl(customBaseUrl)
            if (!urlCheck.isValid) {
                return SshResult.Failure(
                    SshError(
                        kind = ErrorKind.AI_CONFIG_ERROR,
                        title = "Base URL Custom Belum Valid",
                        cause = "${urlCheck.errorMessage} Buka Pengaturan → AI Agent untuk memperbaikinya."
                    )
                )
            }
            val modelCheck = validateCustomModel(model)
            if (!modelCheck.isValid) {
                return SshResult.Failure(
                    SshError(
                        kind = ErrorKind.AI_CONFIG_ERROR,
                        title = "Nama Model Custom Belum Diatur",
                        cause = "${modelCheck.errorMessage} Buka Pengaturan → AI Agent untuk mengisi nama model."
                    )
                )
            }
            customUrlCheck = urlCheck
            modelCheck.normalizedModel
        } else {
            if (cleanKey.isEmpty()) {
                return SshResult.Failure(
                    SshError(
                        kind = ErrorKind.AI_CONFIG_ERROR,
                        title = "API Key ${provider.label} Belum Diatur",
                        cause = "Buka Pengaturan → AI Agent (BYOK) untuk memasukkan API key ${provider.label} Anda secara lokal."
                    )
                )
            }
            model.trim().ifBlank { provider.defaultModel }
        }

        val signal = AbortSignal()
        if (activeTasksByServer.putIfAbsent(server.id, signal) != null) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Task Lain Sedang Berjalan",
                    cause = "Maksimal satu background task AI per koneksi server (${server.name}). Tunggu selesai atau tekan Abort terlebih dahulu."
                )
            )
        }

        return try {
            val rawResponse = when (provider) {
                AiProvider.OPENAI -> callOpenAi(cleanModel, cleanKey, cleanPrompt, server, signal)
                AiProvider.GEMINI -> callGemini(cleanModel, cleanKey, cleanPrompt, server, signal)
                AiProvider.CLAUDE -> callClaude(cleanModel, cleanKey, cleanPrompt, server, signal)
                AiProvider.CUSTOM -> callCustomOpenAi(customUrlCheck!!, cleanModel, cleanKey, cleanPrompt, server, signal)
            }
            when (rawResponse) {
                is SshResult.Failure -> rawResponse
                is SshResult.Success -> {
                    val parsed = parseCommandPlanReply(rawResponse.data)
                    if (parsed.steps.isEmpty()) {
                        SshResult.Failure(
                            SshError(
                                kind = ErrorKind.AI_PROVIDER_ERROR,
                                title = "Respons AI Tidak Menghasilkan Langkah",
                                cause = "Provider ${provider.label} tidak mengembalikan perintah shell yang dapat diproses."
                            )
                        )
                    } else {
                        val plan = AiSequentialEngine.createPlan(
                            server = server,
                            provider = provider,
                            model = cleanModel,
                            prompt = cleanPrompt,
                            parsed = parsed
                        )
                        SshResult.Success(plan)
                    }
                }
            }
        } finally {
            activeTasksByServer.remove(server.id, signal)
        }
    }

    /**
     * Backward-compatible single-command wrapper built on top of generateCommandPlan.
     */
    fun generateCommandProposal(
        server: ServerConfig,
        provider: AiProvider,
        model: String,
        apiKey: String,
        naturalPrompt: String,
        customBaseUrl: String = ""
    ): SshResult<AiCommandProposal> {
        return when (val planRes = generateCommandPlan(server, provider, model, apiKey, naturalPrompt, customBaseUrl)) {
            is SshResult.Failure -> planRes
            is SshResult.Success -> {
                val step = planRes.data.steps.first()
                SshResult.Success(
                    AiCommandProposal(
                        prompt = planRes.data.prompt,
                        provider = planRes.data.provider,
                        model = planRes.data.model,
                        command = step.command,
                        explanation = step.explanation,
                        safety = step.safety
                    )
                )
            }
        }
    }

    /**
     * Execute a single user-confirmed command over SSH.
     * Re-checks AiCommandSafety blocklist right before execution as defense-in-depth.
     */
    fun executeConfirmedCommand(
        server: ServerConfig,
        command: String
    ): SshResult<ExecOutput> {
        val safety = AiCommandSafety.assess(command)
        if (safety.isBlocked) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.AI_BLOCKED,
                    title = "Eksekusi Ditolak oleh Blocklist",
                    cause = safety.reason,
                    detail = "rule=${safety.matchedRule}"
                )
            )
        }

        val signal = AbortSignal()
        if (activeTasksByServer.putIfAbsent(server.id, signal) != null) {
            return SshResult.Failure(
                SshError(
                    kind = ErrorKind.INVALID_INPUT,
                    title = "Task Lain Sedang Berjalan",
                    cause = "Maksimal satu background task per koneksi server (${server.name}). Hentikan (Abort) task aktif terlebih dahulu."
                )
            )
        }

        return try {
            ssh.exec(server, command.trim(), timeoutMs = 45_000L, abortSignal = signal)
        } finally {
            activeTasksByServer.remove(server.id, signal)
        }
    }

    private fun systemInstruction(server: ServerConfig): String {
        return "Anda adalah asisten Linux/SSH untuk SSHKU. Target server: ${server.name} (user: ${server.username}). " +
            "Terjemahkan permintaan pengguna menjadi rencana berurutan 1 sampai 5 langkah perintah shell POSIX/Linux yang ringkas dan aman (gunakan 1 langkah jika permintaan sederhana). " +
            "Balas HANYA dalam format JSON valid tanpa markdown fence: " +
            "{\"summary\": \"ringkasan singkat rencana\", \"steps\": [{\"title\": \"Judul langkah\", \"command\": \"...\", \"explanation\": \"penjelasan singkat bahasa Indonesia\"}]}. " +
            "Jangan pernah membuat perintah destruktif seperti rm -rf /, format disk, atau shutdown/reboot."
    }

    private fun buildOpenAiChatBody(model: String, prompt: String, server: ServerConfig): String {
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0.1)
            put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemInstruction(server)))
                    .put(JSONObject().put("role", "user").put("content", prompt))
            )
        }
        return body.toString()
    }

    private fun callOpenAi(
        model: String,
        apiKey: String,
        prompt: String,
        server: ServerConfig,
        signal: AbortSignal
    ): SshResult<String> {
        val res = postJson(
            urlString = "https://api.openai.com/v1/chat/completions",
            headers = mapOf("Authorization" to "Bearer $apiKey"),
            jsonBody = buildOpenAiChatBody(model, prompt, server),
            apiKeyForSanitization = apiKey,
            provider = AiProvider.OPENAI,
            endpointLabel = AiProvider.OPENAI.endpointHint,
            signal = signal
        )
        return parseOpenAiCompatibleResponseResult(res, AiProvider.OPENAI)
    }

    private fun callCustomOpenAi(
        urlCheck: CustomBaseUrlValidation,
        model: String,
        apiKey: String,
        prompt: String,
        server: ServerConfig,
        signal: AbortSignal
    ): SshResult<String> {
        val headers = if (apiKey.isNotBlank()) {
            mapOf("Authorization" to "Bearer $apiKey")
        } else {
            emptyMap()
        }
        val res = postJson(
            urlString = urlCheck.chatCompletionsUrl,
            headers = headers,
            jsonBody = buildOpenAiChatBody(model, prompt, server),
            apiKeyForSanitization = apiKey,
            provider = AiProvider.CUSTOM,
            endpointLabel = urlCheck.hostDisplay,
            signal = signal
        )
        return parseOpenAiCompatibleResponseResult(res, AiProvider.CUSTOM)
    }

    private fun parseOpenAiCompatibleResponseResult(
        res: SshResult<String>,
        provider: AiProvider
    ): SshResult<String> {
        return when (res) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                val extracted = extractOpenAiCompatibleContent(res.data)
                if (extracted != null) {
                    SshResult.Success(extracted)
                } else {
                    val errDetail = extractProviderErrorMessage(res.data)
                    SshResult.Failure(
                        SshError(
                            kind = ErrorKind.AI_PROVIDER_ERROR,
                            title = "Format Respons ${provider.label} Tidak Dikenali",
                            cause = if (errDetail.isNotBlank()) {
                                "Endpoint ${provider.label} mengembalikan pesan error: $errDetail"
                            } else {
                                "Gagal membaca field choices[0].message.content dari balasan JSON ${provider.label}."
                            },
                            detail = res.data.take(240)
                        )
                    )
                }
            }
        }
    }

    private fun callGemini(
        model: String,
        apiKey: String,
        prompt: String,
        server: ServerConfig,
        signal: AbortSignal
    ): SshResult<String> {
        val body = JSONObject().apply {
            put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction(server))))
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
            put("generationConfig", JSONObject().put("temperature", 0.1))
        }
        // Pass API key strictly in header (x-goog-api-key), NEVER in URL query string.
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/${encodePathSegment(model)}:generateContent"
        val res = postJson(
            urlString = endpoint,
            headers = mapOf("x-goog-api-key" to apiKey),
            jsonBody = body.toString(),
            apiKeyForSanitization = apiKey,
            provider = AiProvider.GEMINI,
            endpointLabel = AiProvider.GEMINI.endpointHint,
            signal = signal
        )
        return when (res) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                try {
                    val root = JSONObject(res.data)
                    val text = root.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text", "") ?: ""
                    SshResult.Success(text)
                } catch (_: Exception) {
                    SshResult.Failure(
                        SshError(
                            kind = ErrorKind.AI_PROVIDER_ERROR,
                            title = "Format Respons Gemini Tidak Dikenali",
                            cause = "Gagal membaca JSON balasan dari Google Gemini."
                        )
                    )
                }
            }
        }
    }

    private fun callClaude(
        model: String,
        apiKey: String,
        prompt: String,
        server: ServerConfig,
        signal: AbortSignal
    ): SshResult<String> {
        val body = JSONObject().apply {
            put("model", model)
            put("max_tokens", 768)
            put("system", systemInstruction(server))
            put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", prompt))
            )
        }
        val res = postJson(
            urlString = "https://api.anthropic.com/v1/messages",
            headers = mapOf(
                "x-api-key" to apiKey,
                "anthropic-version" to "2023-06-01"
            ),
            jsonBody = body.toString(),
            apiKeyForSanitization = apiKey,
            provider = AiProvider.CLAUDE,
            endpointLabel = AiProvider.CLAUDE.endpointHint,
            signal = signal
        )
        return when (res) {
            is SshResult.Failure -> res
            is SshResult.Success -> {
                try {
                    val root = JSONObject(res.data)
                    val text = root.optJSONArray("content")
                        ?.optJSONObject(0)
                        ?.optString("text", "") ?: ""
                    SshResult.Success(text)
                } catch (_: Exception) {
                    SshResult.Failure(
                        SshError(
                            kind = ErrorKind.AI_PROVIDER_ERROR,
                            title = "Format Respons Claude Tidak Dikenali",
                            cause = "Gagal membaca JSON balasan dari Anthropic Claude."
                        )
                    )
                }
            }
        }
    }

    private fun postJson(
        urlString: String,
        headers: Map<String, String>,
        jsonBody: String,
        apiKeyForSanitization: String,
        provider: AiProvider,
        endpointLabel: String,
        signal: AbortSignal
    ): SshResult<String> {
        return try {
            if (signal.isAborted()) {
                return SshResult.Failure(abortedError())
            }
            val resp = httpTransport.execute(
                method = "POST",
                url = urlString,
                headers = headers,
                body = jsonBody,
                connectTimeoutMs = 15_000,
                readTimeoutMs = 30_000,
                signal = signal
            )
            if (signal.isAborted()) return SshResult.Failure(abortedError())

            val safeBody = sanitizeSecret(resp.body, apiKeyForSanitization)
            if (resp.statusCode in 200..299) {
                SshResult.Success(safeBody)
            } else {
                SshResult.Failure(mapHttpError(resp.statusCode, safeBody, provider))
            }
        } catch (t: Throwable) {
            if (signal.isAborted()) return SshResult.Failure(abortedError())
            SshResult.Failure(mapNetworkException(t, provider, endpointLabel, apiKeyForSanitization))
        }
    }

    private fun abortedError(): SshError = SshError(
        kind = ErrorKind.ABORTED,
        title = "Task AI Dihentikan (Aborted)",
        cause = "Permintaan ke provider AI dibatalkan oleh pengguna."
    )

    companion object {
        private const val MAX_PLAN_STEPS = 8
        private val THINK_BLOCK_REGEX = Regex("(?is)<think>.*?</think>")

        fun encodePathSegment(segment: String): String {
            return URLEncoder.encode(segment.trim(), "UTF-8").replace("+", "%20")
        }

        /**
         * Validates and normalizes a Custom OpenAI-compatible Base URL:
         * - Supports both `https://` (recommended) and `http://` for any host (domain, LAN/public IP, or localhost).
         * - Sets `isCleartextHttp = true` and a clear Indonesian warning whenever `http://` is used
         *   (API key and request payloads are transmitted unencrypted).
         * - Rejects embedded credentials (user:pass@), query strings, fragments, non-HTTP(S) schemes, or invalid ports.
         * - Handles trailing slashes, Base URLs already ending with `/v1`, and pasted `/v1/chat/completions`.
         */
        fun validateAndNormalizeCustomBaseUrl(rawUrl: String): CustomBaseUrlValidation {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) {
                return CustomBaseUrlValidation(
                    isValid = false,
                    errorMessage = "Base URL wajib diisi (contoh: https://api.example.com/v1 atau http://192.168.1.10:11434/v1)."
                )
            }
            if (trimmed.any { it.isWhitespace() }) {
                return CustomBaseUrlValidation(
                    isValid = false,
                    errorMessage = "Base URL tidak boleh mengandung spasi."
                )
            }
            val uri = try {
                URI(trimmed)
            } catch (_: URISyntaxException) {
                return CustomBaseUrlValidation(
                    isValid = false,
                    errorMessage = "Format Base URL tidak valid. Gunakan format seperti https://api.example.com/v1 atau http://host:port/v1."
                )
            }

            val scheme = uri.scheme?.lowercase()
            if (scheme != "https" && scheme != "http") {
                return CustomBaseUrlValidation(
                    isValid = false,
                    errorMessage = "Base URL harus diawali https:// atau http://."
                )
            }
            if (!uri.rawUserInfo.isNullOrEmpty()) {
                return CustomBaseUrlValidation(
                    isValid = false,
                    errorMessage = "Base URL tidak boleh menyertakan kredensial (user:pass@) di dalam URL."
                )
            }
            if (!uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) {
                return CustomBaseUrlValidation(
                    isValid = false,
                    errorMessage = "Base URL tidak boleh menyertakan query string (?) atau fragment (#)."
                )
            }

            val host = uri.host?.lowercase()
            if (host.isNullOrBlank()) {
                return CustomBaseUrlValidation(
                    isValid = false,
                    errorMessage = "Nama host pada Base URL tidak valid."
                )
            }
            val port = uri.port
            if (port != -1 && port !in 1..65535) {
                return CustomBaseUrlValidation(
                    isValid = false,
                    errorMessage = "Port pada Base URL harus antara 1 sampai 65535."
                )
            }

            val isLocalHost = host == "localhost" || host == "127.0.0.1" || host == "[::1]"

            var path = (uri.rawPath ?: "").trim().replace(Regex("/{2,}"), "/")
            while (path.endsWith("/")) {
                path = path.dropLast(1)
            }
            if (path.lowercase().endsWith("/v1/chat/completions")) {
                path = path.dropLast("/chat/completions".length)
            } else if (path.lowercase().endsWith("/v1/models")) {
                path = path.dropLast("/models".length)
            }

            val authority = if (port != -1) "$host:$port" else host
            val normalizedBase = "$scheme://$authority$path"
            val v1Root = if (path.equals("/v1", ignoreCase = true) || path.lowercase().endsWith("/v1")) {
                normalizedBase
            } else {
                "$normalizedBase/v1"
            }
            val chatCompletionsUrl = "$v1Root/chat/completions"
            val modelsUrl = "$v1Root/models"
            val isCleartextHttp = scheme == "http"
            val isLocalHttp = isCleartextHttp && isLocalHost
            val warning = when {
                isLocalHttp ->
                    "Peringatan: Base URL memakai HTTP lokal ($authority) tanpa enkripsi TLS — API key dan data permintaan terkirim tanpa enkripsi."
                isCleartextHttp ->
                    "Peringatan: Base URL memakai HTTP tanpa enkripsi TLS ($authority) — API key dan data permintaan terkirim tanpa enkripsi di jaringan. Gunakan HTTPS bila tersedia."
                else -> ""
            }

            return CustomBaseUrlValidation(
                isValid = true,
                normalizedBaseUrl = normalizedBase,
                chatCompletionsUrl = chatCompletionsUrl,
                modelsUrl = modelsUrl,
                hostDisplay = authority,
                isCleartextHttp = isCleartextHttp,
                isLocalHttp = isLocalHttp,
                warningMessage = warning
            )
        }

        fun validateCustomModel(rawModel: String): CustomModelValidation {
            val clean = rawModel.trim()
            if (clean.isEmpty()) {
                return CustomModelValidation(
                    isValid = false,
                    errorMessage = "Nama model wajib diisi (contoh: llama3.1, qwen2.5-coder, gpt-4o-mini)."
                )
            }
            if (clean.any { it.isISOControl() }) {
                return CustomModelValidation(
                    isValid = false,
                    errorMessage = "Nama model mengandung karakter kontrol yang tidak valid."
                )
            }
            return CustomModelValidation(isValid = true, normalizedModel = clean)
        }

        /**
         * Builds the lightweight Test Connection request specification per provider.
         * API key is strictly placed in HTTP headers — NEVER inside the URL.
         * For Custom provider, Authorization header is omitted when apiKey is blank.
         */
        fun buildTestConnectionSpec(
            provider: AiProvider,
            model: String,
            apiKey: String,
            customBaseUrl: String = ""
        ): AiHttpTestSpec {
            val cleanModel = model.trim().ifBlank { provider.defaultModel }
            val cleanKey = apiKey.trim()
            return when (provider) {
                AiProvider.OPENAI -> AiHttpTestSpec(
                    method = "GET",
                    url = "https://api.openai.com/v1/models/${encodePathSegment(cleanModel)}",
                    headers = mapOf("Authorization" to "Bearer $cleanKey")
                )
                AiProvider.GEMINI -> AiHttpTestSpec(
                    method = "GET",
                    url = "https://generativelanguage.googleapis.com/v1beta/models/${encodePathSegment(cleanModel)}",
                    headers = mapOf("x-goog-api-key" to cleanKey)
                )
                AiProvider.CLAUDE -> AiHttpTestSpec(
                    method = "GET",
                    url = "https://api.anthropic.com/v1/models",
                    headers = mapOf(
                        "x-api-key" to cleanKey,
                        "anthropic-version" to "2023-06-01"
                    )
                )
                AiProvider.CUSTOM -> {
                    val check = validateAndNormalizeCustomBaseUrl(customBaseUrl)
                    require(check.isValid) { check.errorMessage }
                    val headers = if (cleanKey.isNotEmpty()) {
                        mapOf("Authorization" to "Bearer $cleanKey")
                    } else {
                        emptyMap()
                    }
                    AiHttpTestSpec(
                        method = "GET",
                        url = check.modelsUrl,
                        headers = headers
                    )
                }
            }
        }

        fun verifyModelInTestResponse(
            provider: AiProvider,
            model: String,
            safeBody: String,
            hasApiKey: Boolean = true
        ): String {
            if (provider == AiProvider.CLAUDE || provider == AiProvider.CUSTOM) {
                try {
                    val root = JSONObject(safeBody)
                    val data = root.optJSONArray("data")
                    if (data != null) {
                        var found = false
                        for (i in 0 until data.length()) {
                            val id = data.optJSONObject(i)?.optString("id", "").orEmpty()
                            if (id.equals(model, ignoreCase = true)) {
                                found = true
                                break
                            }
                        }
                        if (provider == AiProvider.CLAUDE) {
                            return if (found) {
                                "Autentikasi API key valid dan model '$model' tersedia (${data.length()} model aktif)."
                            } else {
                                "Autentikasi API key valid (${data.length()} model tersedia). Pastikan nama model '$model' sesuai akun Anthropic Anda."
                            }
                        } else {
                            val authNote = if (hasApiKey) "dengan API key" else "tanpa API key"
                            return if (found) {
                                "Endpoint Custom merespons ($authNote) dan model '$model' terdaftar (${data.length()} model tersedia)."
                            } else {
                                "Endpoint Custom merespons ($authNote, ${data.length()} model tersedia), tetapi model '$model' tidak tercantum di /models — pastikan nama model tepat."
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            if (provider == AiProvider.CUSTOM) {
                val authNote = if (hasApiKey) "dengan API key" else "tanpa API key"
                return "Endpoint Custom dapat dijangkau ($authNote) dan siap digunakan dengan model '$model'."
            }
            return "Autentikasi API key valid dan model '$model' dapat diakses."
        }

        /**
         * Parses assistant text from an OpenAI-compatible Chat Completions JSON response.
         * Supports:
         * - Standard `choices[0].message.content` as String
         * - Structured `choices[0].message.content` as JSONArray of `{type:"text", text:"..."}`
         * - Legacy `choices[0].text` fallback
         * Strips optional `<think>...</think>` reasoning blocks before returning.
         * Returns null when JSON is invalid, contains no usable choices, or content is blank.
         */
        fun extractOpenAiCompatibleContent(responseJson: String): String? {
            val trimmed = responseJson.trim()
            if (trimmed.isEmpty()) return null
            return try {
                val root = JSONObject(trimmed)
                val choices = root.optJSONArray("choices") ?: return null
                if (choices.length() == 0) return null
                val first = choices.optJSONObject(0) ?: return null

                val rawContent: String? = when {
                    first.has("message") && !first.isNull("message") -> {
                        val msg = first.optJSONObject("message")
                        val contentVal = msg?.opt("content")
                        when (contentVal) {
                            is String -> contentVal
                            is JSONArray -> {
                                val sb = StringBuilder()
                                for (i in 0 until contentVal.length()) {
                                    val part = contentVal.opt(i)
                                    when (part) {
                                        is JSONObject -> {
                                            val t = part.optString("text", "")
                                            if (t.isNotEmpty()) {
                                                if (sb.isNotEmpty()) sb.append('\n')
                                                sb.append(t)
                                            }
                                        }
                                        is String -> {
                                            if (part.isNotEmpty()) {
                                                if (sb.isNotEmpty()) sb.append('\n')
                                                sb.append(part)
                                            }
                                        }
                                    }
                                }
                                sb.toString()
                            }
                            else -> null
                        }
                    }
                    first.has("text") && !first.isNull("text") -> first.optString("text", "")
                    else -> null
                }

                val cleaned = rawContent
                    ?.let { THINK_BLOCK_REGEX.replace(it, "") }
                    ?.trim()
                if (cleaned.isNullOrEmpty()) null else cleaned
            } catch (_: Exception) {
                null
            }
        }

        fun extractProviderErrorMessage(safeBody: String): String {
            val trimmed = safeBody.trim()
            if (trimmed.isEmpty()) return ""
            return try {
                val root = JSONObject(trimmed)
                val errObj = root.optJSONObject("error")
                val msg = when {
                    errObj != null -> errObj.optString("message", "").trim()
                    root.has("error") && root.opt("error") is String -> root.optString("error", "").trim()
                    root.has("message") -> root.optString("message", "").trim()
                    else -> ""
                }
                msg.take(200)
            } catch (_: Exception) {
                ""
            }
        }

        fun sanitizeSecret(text: String, secret: String): String {
            val clean = secret.trim()
            if (clean.isEmpty()) return text
            var out = text.replace(clean, "[REDACTED_API_KEY]")
            val encoded = try {
                URLEncoder.encode(clean, "UTF-8")
            } catch (_: Exception) {
                clean
            }
            if (encoded != clean && encoded.isNotEmpty()) {
                out = out.replace(encoded, "[REDACTED_API_KEY]")
            }
            return out
        }

        fun sanitizeSecrets(text: String, secrets: Collection<String>): String {
            var out = text
            for (s in secrets) {
                out = sanitizeSecret(out, s)
            }
            return out
        }

        fun mapNetworkException(
            t: Throwable,
            provider: AiProvider,
            endpointLabel: String,
            apiKeyForSanitization: String
        ): SshError {
            val safeDetail = sanitizeSecret(t.message ?: t.javaClass.simpleName, apiKeyForSanitization)
            return when (t) {
                is SocketTimeoutException -> SshError(
                    kind = ErrorKind.TIMEOUT,
                    title = "Timeout Menghubungi ${provider.label}",
                    cause = "Server API $endpointLabel tidak merespons dalam batas waktu.",
                    detail = safeDetail
                )
                is UnknownHostException -> SshError(
                    kind = ErrorKind.HOST_UNREACHABLE,
                    title = "Host ${provider.label} Tidak Ditemukan",
                    cause = "Tidak dapat menemukan host $endpointLabel. Periksa Base URL dan koneksi jaringan perangkat Anda.",
                    detail = safeDetail
                )
                is ConnectException -> SshError(
                    kind = ErrorKind.HOST_UNREACHABLE,
                    title = "Koneksi ke ${provider.label} Ditolak",
                    cause = "Gagal terhubung ke $endpointLabel. Pastikan server/layanan AI aktif dan port dapat dijangkau.",
                    detail = safeDetail
                )
                is SSLException -> SshError(
                    kind = ErrorKind.AI_PROVIDER_ERROR,
                    title = "Error Sertifikat TLS/SSL (${provider.label})",
                    cause = "Koneksi HTTPS ke $endpointLabel gagal karena sertifikat TLS/SSL tidak valid atau tidak dipercaya.",
                    detail = safeDetail
                )
                is SecurityException -> SshError(
                    kind = ErrorKind.AI_CONFIG_ERROR,
                    title = "Koneksi ${provider.label} Ditolak Kebijakan Keamanan",
                    cause = safeDetail,
                    detail = safeDetail
                )
                else -> SshError(
                    kind = ErrorKind.AI_PROVIDER_ERROR,
                    title = "Gagal Menghubungi ${provider.label}",
                    cause = "Permintaan jaringan ke endpoint $endpointLabel gagal.",
                    detail = safeDetail
                )
            }
        }

        fun mapHttpError(statusCode: Int, safeBody: String, provider: AiProvider): SshError {
            val extractedMsg = extractProviderErrorMessage(safeBody)
            val snippet = if (extractedMsg.isNotBlank()) extractedMsg else safeBody.take(240)
            return when (statusCode) {
                400 -> SshError(
                    kind = ErrorKind.AI_CONFIG_ERROR,
                    title = "Permintaan ${provider.label} Tidak Valid (HTTP 400)",
                    cause = if (provider == AiProvider.CUSTOM) {
                        "Endpoint Custom menolak format permintaan. Pastikan server kompatibel OpenAI Chat Completions dan nama model benar."
                    } else {
                        "Permintaan ke ${provider.label} tidak valid. Periksa konfigurasi model Anda."
                    },
                    detail = snippet
                )
                401, 403 -> SshError(
                    kind = ErrorKind.AI_CONFIG_ERROR,
                    title = "Autentikasi ${provider.label} Ditolak (HTTP $statusCode)",
                    cause = if (provider == AiProvider.CUSTOM) {
                        "API Key tidak valid atau diperlukan oleh endpoint Custom. Periksa API Key di Pengaturan → AI Agent."
                    } else {
                        "Kunci API ditolak oleh ${provider.label}. Periksa kembali API Key Anda di Pengaturan → AI Agent."
                    },
                    detail = snippet
                )
                404 -> SshError(
                    kind = ErrorKind.AI_CONFIG_ERROR,
                    title = if (provider == AiProvider.CUSTOM) {
                        "Endpoint atau Model Custom Tidak Ditemukan (HTTP 404)"
                    } else {
                        "Model ${provider.label} Tidak Ditemukan (HTTP 404)"
                    },
                    cause = if (provider == AiProvider.CUSTOM) {
                        "Periksa kembali Base URL (otomatis dipetakan ke /v1/models & /v1/chat/completions) serta nama model di Pengaturan."
                    } else {
                        "Nama model tidak tersedia untuk akun API Anda. Periksa nama model di Pengaturan."
                    },
                    detail = snippet
                )
                405 -> SshError(
                    kind = ErrorKind.AI_CONFIG_ERROR,
                    title = "Metode HTTP Tidak Didukung (HTTP 405)",
                    cause = "Endpoint ${provider.label} menolak metode HTTP. Periksa kembali Base URL di Pengaturan.",
                    detail = snippet
                )
                429 -> SshError(
                    kind = ErrorKind.AI_PROVIDER_ERROR,
                    title = "Batas Kuota / Rate Limit (HTTP 429)",
                    cause = "Kuota API ${provider.label} tercapai atau terlalu banyak permintaan. Coba lagi nanti.",
                    detail = snippet
                )
                in 500..599 -> SshError(
                    kind = ErrorKind.AI_PROVIDER_ERROR,
                    title = "Gangguan Server ${provider.label} (HTTP $statusCode)",
                    cause = "Server API ${provider.label} mengalami error internal (HTTP $statusCode). Coba lagi beberapa saat.",
                    detail = snippet
                )
                else -> SshError(
                    kind = ErrorKind.AI_PROVIDER_ERROR,
                    title = "Error Provider ${provider.label} (HTTP $statusCode)",
                    cause = "API ${provider.label} mengembalikan status HTTP $statusCode.",
                    detail = snippet
                )
            }
        }

        /**
         * Parses either:
         * 1. Multi-step JSON: {"summary": "...", "steps": [{"title": "...", "command": "...", "explanation": "..."}]}
         * 2. Array JSON: {"summary": "...", "commands": ["cmd1", "cmd2"]}
         * 3. Legacy single-command JSON: {"command": "...", "explanation": "..."}
         * 4. Fenced shell code block (splits multiple command lines into sequential steps)
         * 5. Fallback single line command
         */
        fun parseCommandPlanReply(rawText: String): ParsedCommandPlan {
            val trimmed = THINK_BLOCK_REGEX.replace(rawText, "").trim()
            if (trimmed.isEmpty()) return ParsedCommandPlan("", emptyList())

            val jsonCandidate = extractJsonObject(trimmed)
            if (jsonCandidate != null) {
                try {
                    val o = JSONObject(jsonCandidate)
                    val summary = o.optString("summary", o.optString("explanation", "")).trim()
                    val stepsArr = o.optJSONArray("steps")
                    if (stepsArr != null && stepsArr.length() > 0) {
                        val parsedSteps = ArrayList<ParsedPlanStep>()
                        for (i in 0 until minOf(stepsArr.length(), MAX_PLAN_STEPS)) {
                            val item = stepsArr.opt(i)
                            when (item) {
                                is JSONObject -> {
                                    val cmd = item.optString("command", "").trim()
                                    if (cmd.isNotEmpty()) {
                                        parsedSteps.add(
                                            ParsedPlanStep(
                                                title = item.optString("title", "").trim().ifBlank { "Langkah ${parsedSteps.size + 1}" },
                                                command = cmd,
                                                explanation = item.optString("explanation", "").trim()
                                            )
                                        )
                                    }
                                }
                                is String -> {
                                    val cmd = item.trim()
                                    if (cmd.isNotEmpty()) {
                                        parsedSteps.add(
                                            ParsedPlanStep(
                                                title = "Langkah ${parsedSteps.size + 1}",
                                                command = cmd,
                                                explanation = ""
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        if (parsedSteps.isNotEmpty()) {
                            return ParsedCommandPlan(summary, parsedSteps)
                        }
                    }

                    val cmdsArr = o.optJSONArray("commands")
                    if (cmdsArr != null && cmdsArr.length() > 0) {
                        val parsedSteps = ArrayList<ParsedPlanStep>()
                        for (i in 0 until minOf(cmdsArr.length(), MAX_PLAN_STEPS)) {
                            val cmd = cmdsArr.optString(i, "").trim()
                            if (cmd.isNotEmpty()) {
                                parsedSteps.add(
                                    ParsedPlanStep(
                                        title = "Langkah ${parsedSteps.size + 1}",
                                        command = cmd,
                                        explanation = ""
                                    )
                                )
                            }
                        }
                        if (parsedSteps.isNotEmpty()) {
                            return ParsedCommandPlan(summary, parsedSteps)
                        }
                    }

                    val singleCmd = o.optString("command", "").trim()
                    val singleExp = o.optString("explanation", "").trim()
                    if (singleCmd.isNotEmpty()) {
                        return ParsedCommandPlan(
                            summary = summary.ifBlank { singleExp },
                            steps = listOf(ParsedPlanStep("Langkah 1", singleCmd, singleExp))
                        )
                    }
                } catch (_: Exception) {
                }
            }

            // Fallback: extract code fence ```sh ... ```
            val fenceRegex = Regex("```(?:bash|sh|shell|zsh)?\\s*\\n([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
            val m = fenceRegex.find(trimmed)
            if (m != null) {
                val block = m.groupValues[1].trim()
                val exp = trimmed.replace(m.value, "").trim()
                val lines = block.lineSequence()
                    .map { it.trim().removePrefix("$ ").trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .take(MAX_PLAN_STEPS)
                    .toList()
                if (lines.isNotEmpty()) {
                    val steps = lines.mapIndexed { idx, cmd ->
                        ParsedPlanStep("Langkah ${idx + 1}", cmd, if (lines.size == 1) exp else "")
                    }
                    return ParsedCommandPlan(exp, steps)
                }
            }

            // Last fallback: single line command
            val firstLine = trimmed.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            val clean = firstLine.removePrefix("$ ").trim()
            return if (clean.isNotEmpty()) {
                ParsedCommandPlan("", listOf(ParsedPlanStep("Langkah 1", clean, "")))
            } else {
                ParsedCommandPlan("", emptyList())
            }
        }

        /**
         * Backward-compatible single-command reply parser.
         */
        fun parseModelReply(rawText: String): Pair<String, String> {
            val plan = parseCommandPlanReply(rawText)
            val first = plan.steps.firstOrNull() ?: return "" to ""
            return first.command to first.explanation.ifBlank { plan.summary }
        }

        private fun extractJsonObject(text: String): String? {
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start >= 0 && end > start) {
                return text.substring(start, end + 1)
            }
            return null
        }
    }
}
