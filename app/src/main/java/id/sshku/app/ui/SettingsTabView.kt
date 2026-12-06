package id.sshku.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Environment
import android.os.Handler
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import id.sshku.app.data.AppPreferences
import id.sshku.app.model.AiConnectionTestResult
import id.sshku.app.model.AiProvider
import id.sshku.app.model.Tier
import id.sshku.app.security.CryptoBox
import id.sshku.app.service.AiAgentService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService

class SettingsTabView(
    private val ctx: Context,
    private val prefs: AppPreferences,
    private val aiService: AiAgentService,
    private val executor: ExecutorService,
    private val mainHandler: Handler,
    private val onTierChanged: (Tier) -> Unit,
    private val onOpenPaywall: (Tier) -> Unit,
    private val onRequestExportBackup: (includeSecrets: Boolean) -> Unit,
    private val onRequestImportBackup: () -> Unit
) {
    private val content = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 24))
    }

    val root: ScrollView = ScrollView(ctx).apply {
        addView(content)
    }

    private val subSectionHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val aiSectionHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val securitySectionHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val backupSectionHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val infoText = UiKit.makeText(ctx, "", 12f, UiKit.COLOR_TEXT_SECONDARY, mono = true)

    private val aiTestResults = LinkedHashMap<AiProvider, AiConnectionTestResult>()
    private val aiTestingProviders = HashSet<AiProvider>()
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

    init {
        content.addView(UiKit.makeText(ctx, "Pengaturan SSHKU", 18f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
        content.addView(
            UiKit.makeText(
                ctx,
                "Kelola langganan sandbox, AI Agent BYOK, keamanan App Lock & Host Keys, serta Backup/Restore JSON.",
                12f,
                UiKit.COLOR_TEXT_SECONDARY
            ).apply { setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 12)) }
        )

        content.addView(subSectionHost, UiKit.lpMatchWrap(bottomDp = 12, ctx = ctx))
        content.addView(aiSectionHost, UiKit.lpMatchWrap(bottomDp = 12, ctx = ctx))
        content.addView(securitySectionHost, UiKit.lpMatchWrap(bottomDp = 12, ctx = ctx))
        content.addView(backupSectionHost, UiKit.lpMatchWrap(bottomDp = 12, ctx = ctx))

        val infoCard = UiKit.makeCard(ctx, 12).apply {
            addView(UiKit.makeText(ctx, "Informasi Aplikasi & Keamanan", 14f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
            addView(infoText.apply { setPadding(0, UiKit.dp(ctx, 8), 0, 0) })
        }
        content.addView(infoCard, UiKit.lpMatchWrap())

        refresh()
    }

    fun refresh() {
        renderSubscriptionSection()
        renderAiSection()
        renderSecuritySection()
        renderBackupSection()
        renderInfoSection()
    }

    // ==================== 1. SUBSCRIPTION & PAYWALL (SANDBOX) ====================

    private fun renderSubscriptionSection() {
        subSectionHost.removeAllViews()
        val activeTier = prefs.getTier()
        val sub = prefs.getSandboxSubscription()

        val card = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, "Langganan & Tier (Sandbox)", 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
            }
        )
        top.addView(UiKit.makeBadge(ctx, "${activeTier.label} • ${activeTier.priceLabel}", UiKit.COLOR_ACCENT_DARK, Color.WHITE))
        card.addView(top)

        card.addView(
            UiKit.makeText(ctx, activeTier.summary, 12f, UiKit.COLOR_TEXT_SECONDARY).apply {
                setPadding(0, UiKit.dp(ctx, 6), 0, UiKit.dp(ctx, 10))
            }
        )

        val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(
            UiKit.makeButton(ctx, "Buka Paywall (Pro / Premium)", UiKit.COLOR_PURPLE_BG, Color.WHITE, small = true) {
                onOpenPaywall(Tier.PREMIUM)
            }
        )
        UiKit.addSpacer(btnRow, ctx, widthDp = 8)
        btnRow.addView(
            UiKit.makeButton(ctx, "Restore", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                val restored = prefs.restoreSandboxPurchase()
                if (restored != null) {
                    Toast.makeText(ctx, "Dipulihkan: ${restored.label} (Sandbox)", Toast.LENGTH_SHORT).show()
                    refresh()
                    onTierChanged(restored)
                } else {
                    Toast.makeText(ctx, "Belum ada pembelian sandbox tersimpan", Toast.LENGTH_SHORT).show()
                }
            }
        )
        card.addView(btnRow)

        if (sub.receiptId.isNotBlank()) {
            card.addView(
                UiKit.makeText(
                    ctx,
                    "Struk Sandbox: ${sub.receiptId} (${sub.purchasedTier.label})",
                    11f,
                    UiKit.COLOR_GREEN,
                    mono = true
                ).apply { setPadding(0, UiKit.dp(ctx, 6), 0, 0) }
            )
        }

        // Quick local tier switcher for QA testing Free/Pro/Premium lock widgets
        card.addView(
            UiKit.makeText(ctx, "Pengalih Cepat Tier Lokal (QA Sandbox):", 11.5f, UiKit.COLOR_TEXT_SECONDARY).apply {
                setPadding(0, UiKit.dp(ctx, 10), 0, UiKit.dp(ctx, 6))
            }
        )
        val chipRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (tier in Tier.values()) {
            chipRow.addView(
                UiKit.makeChip(ctx, "${tier.label} (${tier.priceLabel})", tier == activeTier) {
                    prefs.setTier(tier)
                    refresh()
                    onTierChanged(tier)
                    Toast.makeText(ctx, "Tier lokal: ${tier.label}", Toast.LENGTH_SHORT).show()
                }
            )
            UiKit.addSpacer(chipRow, ctx, widthDp = 6)
        }
        card.addView(chipRow)
        subSectionHost.addView(card)
    }

    // ==================== 2. AI AGENT (BYOK) ====================

    private fun isProviderConfigured(provider: AiProvider): Boolean {
        return if (provider == AiProvider.CUSTOM) {
            AiAgentService.validateAndNormalizeCustomBaseUrl(prefs.getAiCustomBaseUrl()).isValid &&
                AiAgentService.validateCustomModel(prefs.getAiModel(AiProvider.CUSTOM)).isValid
        } else {
            prefs.hasAiApiKey(provider)
        }
    }

    private fun renderAiSection() {
        aiSectionHost.removeAllViews()
        val activeProvider = prefs.getAiProvider()
        val hasKey = prefs.hasAiApiKey(activeProvider)
        val currentModel = prefs.getAiModel(activeProvider)
        val customBaseUrl = prefs.getAiCustomBaseUrl()
        val customUrlCheck = if (activeProvider == AiProvider.CUSTOM) {
            AiAgentService.validateAndNormalizeCustomBaseUrl(customBaseUrl)
        } else {
            null
        }
        val customConfigured = activeProvider == AiProvider.CUSTOM &&
            customUrlCheck?.isValid == true &&
            AiAgentService.validateCustomModel(currentModel).isValid

        val card = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, "AI Agent Terminal (BYOK)", 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
            }
        )
        val (badgeText, badgeBg, badgeFg) = if (activeProvider == AiProvider.CUSTOM) {
            when {
                customConfigured && customUrlCheck?.isCleartextHttp == true ->
                    Triple(if (hasKey) "HTTP • Key Aktif" else "HTTP • Tanpa Key", UiKit.COLOR_AMBER_BG, UiKit.COLOR_AMBER)
                customConfigured && hasKey -> Triple("Siap (Key Aktif)", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN)
                customConfigured -> Triple("Siap (Tanpa Key)", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN)
                else -> Triple("Belum Diatur", UiKit.COLOR_AMBER_BG, UiKit.COLOR_AMBER)
            }
        } else {
            if (hasKey) {
                Triple("Key Aktif", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN)
            } else {
                Triple("Key Kosong", UiKit.COLOR_AMBER_BG, UiKit.COLOR_AMBER)
            }
        }
        top.addView(UiKit.makeBadge(ctx, badgeText, badgeBg, badgeFg))
        card.addView(top)

        card.addView(
            UiKit.makeText(
                ctx,
                "Pilih provider AI (OpenAI, Gemini, Claude, atau Custom OpenAI-compatible). API key disimpan terenkripsi Android Keystore, tidak pernah ke log, riwayat tugas, atau backup JSON.",
                12f,
                UiKit.COLOR_TEXT_SECONDARY
            ).apply { setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 8)) }
        )

        val providerRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in AiProvider.values()) {
            val suffix = if (isProviderConfigured(p)) " ✓" else ""
            providerRow.addView(
                UiKit.makeChip(ctx, "${p.settingsLabel()}$suffix", p == activeProvider) {
                    prefs.setAiProvider(p)
                    refresh()
                }
            )
            UiKit.addSpacer(providerRow, ctx, widthDp = 6)
        }
        val providerScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(providerRow)
        }
        card.addView(providerScroll, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        val summaryInfo = if (activeProvider == AiProvider.CUSTOM) {
            buildString {
                append("Provider: ").append(activeProvider.settingsLabel()).append('\n')
                append("Base URL: ").append(customBaseUrl.ifBlank { "(belum diatur)" }).append('\n')
                if (customUrlCheck?.isValid == true) {
                    append("Chat API: ").append(customUrlCheck.chatCompletionsUrl).append('\n')
                }
                append("Model   : ").append(currentModel.ifBlank { "(belum diatur)" }).append('\n')
                append("API Key : ").append(if (hasKey) "Tersimpan (terenkripsi Keystore)" else "Opsional (tidak diatur)")
            }
        } else {
            "Model ${activeProvider.label}: $currentModel\nEndpoint: https://${activeProvider.endpointHint}"
        }
        card.addView(
            UiKit.makeText(
                ctx,
                summaryInfo,
                11.5f,
                UiKit.COLOR_ACCENT,
                mono = true
            ).apply { setPadding(0, 0, 0, UiKit.dp(ctx, 8)) }
        )

        if (activeProvider == AiProvider.CUSTOM && customUrlCheck?.isValid == true && customUrlCheck.isCleartextHttp) {
            val warnDetail = if (hasKey) {
                "API key Custom Anda dan data permintaan akan terkirim tanpa enkripsi (cleartext) ke ${customUrlCheck.hostDisplay}. Gunakan HTTPS jika server mendukungnya."
            } else {
                "Base URL memakai HTTP tanpa enkripsi TLS (${customUrlCheck.hostDisplay}). Jika Anda mengisi API key, API key akan terkirim tanpa enkripsi di jaringan."
            }
            val warnBanner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = UiKit.roundedBg(ctx, UiKit.COLOR_AMBER_BG, 8, UiKit.COLOR_AMBER, 1)
                val p = UiKit.dp(ctx, 8)
                setPadding(p, p, p, p)
                addView(
                    UiKit.makeText(
                        ctx,
                        "⚠ Peringatan Keamanan: Base URL Memakai HTTP Tanpa Enkripsi",
                        11.5f,
                        UiKit.COLOR_AMBER,
                        bold = true
                    )
                )
                addView(
                    UiKit.makeText(
                        ctx,
                        warnDetail,
                        11f,
                        UiKit.COLOR_TEXT_PRIMARY
                    ).apply { setPadding(0, UiKit.dp(ctx, 3), 0, 0) }
                )
            }
            card.addView(warnBanner, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        }

        val isTesting = aiTestingProviders.contains(activeProvider)
        val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(
            UiKit.makeButton(
                ctx,
                if (activeProvider == AiProvider.CUSTOM) "Atur Custom API" else "Atur Key & Model",
                UiKit.COLOR_ACCENT_DARK,
                Color.WHITE,
                small = true
            ) {
                showAiConfigDialog(activeProvider)
            }
        )
        UiKit.addSpacer(btnRow, ctx, widthDp = 8)
        btnRow.addView(
            UiKit.makeButton(
                ctx,
                if (isTesting) "Menguji…" else "Uji Koneksi",
                UiKit.COLOR_GREEN_BG,
                UiKit.COLOR_GREEN,
                small = true
            ) {
                if (!isTesting) runAiConnectionTest(activeProvider)
            }.apply { isEnabled = !isTesting }
        )
        if (hasKey) {
            UiKit.addSpacer(btnRow, ctx, widthDp = 8)
            btnRow.addView(
                UiKit.makeButton(ctx, "Hapus Key", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                    prefs.setAiApiKey(activeProvider, "")
                    aiTestResults.remove(activeProvider)
                    Toast.makeText(ctx, "API Key ${activeProvider.label} dihapus", Toast.LENGTH_SHORT).show()
                    refresh()
                }
            )
        }
        card.addView(btnRow)

        if (isTesting) {
            val loadingText = if (activeProvider == AiProvider.CUSTOM) {
                val target = customUrlCheck?.hostDisplay?.ifBlank { customBaseUrl } ?: customBaseUrl
                "Menguji koneksi ke Custom ($target, model: $currentModel)…"
            } else {
                "Menguji koneksi HTTPS ke ${activeProvider.label} ($currentModel)…"
            }
            val loadingBanner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = UiKit.roundedBg(ctx, UiKit.COLOR_CONSOLE_BG, 8, UiKit.COLOR_BORDER, 1)
                val p = UiKit.dp(ctx, 10)
                setPadding(p, p, p, p)
                addView(
                    UiKit.makeText(
                        ctx,
                        loadingText,
                        12f,
                        UiKit.COLOR_ACCENT,
                        mono = true
                    )
                )
            }
            card.addView(loadingBanner, UiKit.lpMatchWrap(topDp = 8, ctx = ctx))
        } else {
            val result = aiTestResults[activeProvider]
            if (result != null) {
                val resBg = if (result.success) UiKit.COLOR_GREEN_BG else 0xFF2B1215.toInt()
                val resBorder = if (result.success) UiKit.COLOR_GREEN else UiKit.COLOR_RED
                val titleColor = if (result.success) UiKit.COLOR_GREEN else 0xFFFCA5A5.toInt()
                val icon = if (result.success) "✓ SUKSES" else "✗ GAGAL"
                val statusBox = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = UiKit.roundedBg(ctx, resBg, 8, resBorder, 1)
                    val p = UiKit.dp(ctx, 10)
                    setPadding(p, p, p, p)
                    addView(UiKit.makeText(ctx, "$icon • ${result.message}", 12f, titleColor, bold = true))
                    if (result.detail.isNotBlank()) {
                        addView(
                            UiKit.makeText(ctx, result.detail, 11.5f, UiKit.COLOR_TEXT_PRIMARY).apply {
                                setPadding(0, UiKit.dp(ctx, 4), 0, 0)
                            }
                        )
                    }
                }
                card.addView(statusBox, UiKit.lpMatchWrap(topDp = 8, ctx = ctx))
            }
        }

        aiSectionHost.addView(card)
    }

    private fun runAiConnectionTest(provider: AiProvider) {
        val model = prefs.getAiModel(provider)
        val apiKey = prefs.getAiApiKey(provider)
        val customBaseUrl = if (provider == AiProvider.CUSTOM) prefs.getAiCustomBaseUrl() else ""

        if (provider == AiProvider.CUSTOM) {
            val urlCheck = AiAgentService.validateAndNormalizeCustomBaseUrl(customBaseUrl)
            if (!urlCheck.isValid) {
                aiTestResults[provider] = AiConnectionTestResult(
                    provider = provider,
                    model = model,
                    success = false,
                    latencyMs = 0L,
                    message = "Base URL Custom belum valid.",
                    detail = "${urlCheck.errorMessage} Ketuk 'Atur Custom API' untuk mengaturnya."
                )
                renderAiSection()
                return
            }
            val modelCheck = AiAgentService.validateCustomModel(model)
            if (!modelCheck.isValid) {
                aiTestResults[provider] = AiConnectionTestResult(
                    provider = provider,
                    model = "",
                    success = false,
                    latencyMs = 0L,
                    message = "Nama model Custom belum diatur.",
                    detail = "${modelCheck.errorMessage} Ketuk 'Atur Custom API' untuk mengaturnya."
                )
                renderAiSection()
                return
            }
        } else if (apiKey.isBlank()) {
            aiTestResults[provider] = AiConnectionTestResult(
                provider = provider,
                model = model,
                success = false,
                latencyMs = 0L,
                message = "API Key ${provider.label} belum diatur.",
                detail = "Ketuk 'Atur Key & Model' untuk menyimpan API Key lokal sebelum menguji koneksi."
            )
            renderAiSection()
            return
        }

        aiTestingProviders.add(provider)
        renderAiSection()
        executor.execute {
            val res = aiService.testConnection(provider, model, apiKey, customBaseUrl)
            mainHandler.post {
                aiTestingProviders.remove(provider)
                aiTestResults[provider] = res
                renderAiSection()
            }
        }
    }

    private fun showAiConfigDialog(provider: AiProvider) {
        if (provider == AiProvider.CUSTOM) {
            showCustomAiConfigDialog()
            return
        }
        val modelInput = UiKit.makeInput(ctx, provider.defaultModel, prefs.getAiModel(provider))
        val keyInput = UiKit.makeInput(
            ctx,
            if (prefs.hasAiApiKey(provider)) "•••••••• (isi baru untuk mengganti)" else "Tempel API Key ${provider.label}"
        ).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Nama Model (${provider.label})", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(modelInput, UiKit.lpMatchWrap(topDp = 4, bottomDp = 10, ctx = ctx))
            addView(UiKit.makeText(ctx, "API Key (tersimpan terenkripsi lokal, tidak pernah dicatat)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(keyInput, UiKit.lpMatchWrap(topDp = 4, ctx = ctx))
        }

        AlertDialog.Builder(ctx)
            .setTitle("Konfigurasi ${provider.label}")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setNeutralButton("Simpan & Uji") { _, _ ->
                val newModel = modelInput.text.toString().trim().ifBlank { provider.defaultModel }
                prefs.setAiModel(provider, newModel)
                val newKey = keyInput.text.toString().trim()
                if (newKey.isNotEmpty()) {
                    prefs.setAiApiKey(provider, newKey)
                }
                aiTestResults.remove(provider)
                refresh()
                runAiConnectionTest(provider)
            }
            .setPositiveButton("Simpan") { _, _ ->
                val newModel = modelInput.text.toString().trim().ifBlank { provider.defaultModel }
                prefs.setAiModel(provider, newModel)
                val newKey = keyInput.text.toString().trim()
                if (newKey.isNotEmpty()) {
                    prefs.setAiApiKey(provider, newKey)
                }
                aiTestResults.remove(provider)
                Toast.makeText(ctx, "Konfigurasi ${provider.label} disimpan", Toast.LENGTH_SHORT).show()
                refresh()
            }
            .show()
    }

    private fun showCustomAiConfigDialog() {
        val baseUrlInput = UiKit.makeInput(
            ctx,
            "https://api.example.com/v1 atau http://192.168.1.10:11434/v1",
            prefs.getAiCustomBaseUrl()
        ).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val urlPreviewText = UiKit.makeText(
            ctx,
            "",
            11.5f,
            UiKit.COLOR_TEXT_SECONDARY,
            mono = true
        )
        val httpWarningText = UiKit.makeText(
            ctx,
            "",
            11.5f,
            UiKit.COLOR_AMBER,
            bold = true
        )
        val httpWarningBanner = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundedBg(ctx, UiKit.COLOR_AMBER_BG, 8, UiKit.COLOR_AMBER, 1)
            val p = UiKit.dp(ctx, 8)
            setPadding(p, p, p, p)
            visibility = View.GONE
            addView(httpWarningText)
        }
        val modelInput = UiKit.makeInput(
            ctx,
            "mis. llama3.1, qwen2.5-coder, gpt-4o-mini",
            prefs.getAiModel(AiProvider.CUSTOM)
        )
        val keyInput = UiKit.makeInput(
            ctx,
            if (prefs.hasAiApiKey(AiProvider.CUSTOM)) {
                "•••••••• (kosongkan untuk tetap memakai key lama)"
            } else {
                "Opsional — kosongkan bila endpoint tanpa auth"
            }
        ).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val errorBanner = UiKit.makeText(ctx, "", 12f, 0xFFFCA5A5.toInt(), bold = true).apply {
            visibility = View.GONE
            setPadding(0, UiKit.dp(ctx, 8), 0, 0)
        }

        fun updateUrlPreview(raw: String) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                urlPreviewText.setTextColor(UiKit.COLOR_TEXT_SECONDARY)
                urlPreviewText.text = "Mendukung HTTPS (disarankan) atau HTTP untuk host mana pun. Akhiran /v1 ditangani otomatis."
                httpWarningBanner.visibility = View.GONE
                return
            }
            val check = AiAgentService.validateAndNormalizeCustomBaseUrl(trimmed)
            when {
                !check.isValid -> {
                    urlPreviewText.setTextColor(0xFFFCA5A5.toInt())
                    urlPreviewText.text = "✗ ${check.errorMessage}"
                    httpWarningBanner.visibility = View.GONE
                }
                check.isCleartextHttp -> {
                    urlPreviewText.setTextColor(UiKit.COLOR_AMBER)
                    urlPreviewText.text = "⚠ Chat API (HTTP): ${check.chatCompletionsUrl}"
                    httpWarningText.text = "⚠ ${check.warningMessage}"
                    httpWarningBanner.visibility = View.VISIBLE
                }
                else -> {
                    urlPreviewText.setTextColor(UiKit.COLOR_GREEN)
                    urlPreviewText.text = "✓ Chat API: ${check.chatCompletionsUrl}"
                    httpWarningBanner.visibility = View.GONE
                }
            }
        }

        baseUrlInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                errorBanner.visibility = View.GONE
                updateUrlPreview(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        updateUrlPreview(baseUrlInput.text.toString())

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Base URL (OpenAI-compatible)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(baseUrlInput, UiKit.lpMatchWrap(topDp = 4, bottomDp = 6, ctx = ctx))
            addView(urlPreviewText, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))
            addView(httpWarningBanner, UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx))
            addView(UiKit.makeText(ctx, "Nama Model (wajib)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(modelInput, UiKit.lpMatchWrap(topDp = 4, bottomDp = 10, ctx = ctx))
            addView(
                UiKit.makeText(
                    ctx,
                    "API Key (opsional; terenkripsi Android Keystore, tidak pernah ke log/riwayat/backup)",
                    12f,
                    UiKit.COLOR_TEXT_SECONDARY,
                    bold = true
                )
            )
            addView(keyInput, UiKit.lpMatchWrap(topDp = 4, ctx = ctx))
            addView(errorBanner, UiKit.lpMatchWrap())
        }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Konfigurasi Custom (OpenAI-compatible)")
            .setView(ScrollView(ctx).apply { addView(box) })
            .setNegativeButton("Batal", null)
            .setNeutralButton("Simpan & Uji", null)
            .setPositiveButton("Simpan", null)
            .create()

        fun validateAndSave(thenTest: Boolean) {
            val urlCheck = AiAgentService.validateAndNormalizeCustomBaseUrl(baseUrlInput.text.toString())
            if (!urlCheck.isValid) {
                errorBanner.text = urlCheck.errorMessage
                errorBanner.visibility = View.VISIBLE
                baseUrlInput.requestFocus()
                return
            }
            val modelCheck = AiAgentService.validateCustomModel(modelInput.text.toString())
            if (!modelCheck.isValid) {
                errorBanner.text = modelCheck.errorMessage
                errorBanner.visibility = View.VISIBLE
                modelInput.requestFocus()
                return
            }

            prefs.setAiCustomBaseUrl(urlCheck.normalizedBaseUrl)
            prefs.setAiModel(AiProvider.CUSTOM, modelCheck.normalizedModel)
            val newKey = keyInput.text.toString().trim()
            if (newKey.isNotEmpty()) {
                prefs.setAiApiKey(AiProvider.CUSTOM, newKey)
            }
            aiTestResults.remove(AiProvider.CUSTOM)
            dialog.dismiss()
            if (thenTest) {
                refresh()
                runAiConnectionTest(AiProvider.CUSTOM)
            } else {
                val warnNote = if (urlCheck.isCleartextHttp) " (⚠ HTTP tanpa enkripsi — API key tidak terenkripsi)" else ""
                Toast.makeText(ctx, "Konfigurasi Custom disimpan$warnNote", Toast.LENGTH_SHORT).show()
                refresh()
            }
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { validateAndSave(thenTest = false) }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { validateAndSave(thenTest = true) }
        }
        dialog.show()
    }

    // ==================== 3. SECURITY: APP LOCK PIN & TOFU HOST KEYS ====================

    private fun renderSecuritySection() {
        securitySectionHost.removeAllViews()
        val pinEnabled = prefs.isPinEnabled()
        val hostKeys = prefs.getAllHostKeys()

        val card = UiKit.makeCard(ctx, 12)
        card.addView(UiKit.makeText(ctx, "Keamanan & App Lock", 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
        card.addView(
            UiKit.makeText(
                ctx,
                "App Lock PIN: ${if (pinEnabled) "AKTIF (terkunci saat buka/kembali dari latar)" else "Nonaktif"}\n" +
                    "Catatan: menggunakan PIN lokal (salted SHA-256); biometrik AndroidX tidak dibundel di build manual tanpa Gradle.\n" +
                    "Host Key TOFU tersimpan: ${hostKeys.size} server.",
                12f,
                UiKit.COLOR_TEXT_SECONDARY
            ).apply { setPadding(0, UiKit.dp(ctx, 6), 0, UiKit.dp(ctx, 10)) }
        )

        val row1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(
            UiKit.makeButton(
                ctx,
                if (pinEnabled) "Ubah PIN" else "Aktifkan PIN",
                UiKit.COLOR_ACCENT_DARK,
                Color.WHITE,
                small = true
            ) {
                PinLockOverlay.showSetPinDialog(ctx, prefs) { refresh() }
            }
        )
        if (pinEnabled) {
            UiKit.addSpacer(row1, ctx, widthDp = 8)
            row1.addView(
                UiKit.makeButton(ctx, "Nonaktifkan PIN", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                    PinLockOverlay.showDisablePinDialog(ctx, prefs) { refresh() }
                }
            )
        }
        card.addView(row1)

        val row2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 8), 0, 0)
        }
        row2.addView(
            UiKit.makeButton(ctx, "Kelola Host Keys (${hostKeys.size})", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_AMBER, small = true) {
                showHostKeysDialog()
            }
        )
        card.addView(row2)
        securitySectionHost.addView(card)
    }

    private fun showHostKeysDialog() {
        val keys = prefs.getAllHostKeys()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 14)
            setPadding(p, p, p, p)
        }
        var dialogRef: AlertDialog? = null

        if (keys.isEmpty()) {
            container.addView(
                UiKit.makeText(
                    ctx,
                    "Belum ada fingerprint host key tersimpan.\nFingerprint SHA-256 akan otomatis disimpan pada koneksi pertama (TOFU) dan diperingatkan jika berubah.",
                    12.5f,
                    UiKit.COLOR_TEXT_SECONDARY
                )
            )
        } else {
            for (k in keys) {
                val item = UiKit.makeCard(ctx, 10)
                item.addView(UiKit.makeText(ctx, "${k.hostPort} (${k.keyType})", 13.5f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
                item.addView(
                    UiKit.makeText(ctx, k.fingerprintSha256, 11f, UiKit.COLOR_ACCENT, mono = true).apply {
                        setPadding(0, UiKit.dp(ctx, 3), 0, UiKit.dp(ctx, 3))
                    }
                )
                item.addView(
                    UiKit.makeText(ctx, "Tersimpan: ${dateFmt.format(Date(k.firstSeenMs))}", 11f, UiKit.COLOR_TEXT_SECONDARY)
                )
                UiKit.addSpacer(item, ctx, heightDp = 6)
                item.addView(
                    UiKit.makeButton(ctx, "Hapus Fingerprint", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                        prefs.removeHostKey(k.hostPort)
                        Toast.makeText(ctx, "Host key ${k.hostPort} dihapus", Toast.LENGTH_SHORT).show()
                        refresh()
                        dialogRef?.dismiss()
                        showHostKeysDialog()
                    }
                )
                container.addView(item, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
            }
        }

        dialogRef = AlertDialog.Builder(ctx)
            .setTitle("Daftar Host Key Fingerprints (TOFU)")
            .setView(ScrollView(ctx).apply { addView(container) })
            .setNegativeButton("Tutup", null)
            .create()
        dialogRef.show()
    }

    // ==================== 4. BACKUP / RESTORE JSON ====================

    private fun renderBackupSection() {
        backupSectionHost.removeAllViews()
        val card = UiKit.makeCard(ctx, 12)
        card.addView(UiKit.makeText(ctx, "Backup & Restore Konfigurasi (JSON)", 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
        card.addView(
            UiKit.makeText(
                ctx,
                "Ekspor atau pulihkan daftar server, grup, quick commands, dan bookmark SFTP ke berkas JSON melalui pemilih berkas sistem.",
                12f,
                UiKit.COLOR_TEXT_SECONDARY
            ).apply { setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 10)) }
        )

        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(
            UiKit.makeButton(ctx, "Ekspor JSON", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                AlertDialog.Builder(ctx)
                    .setTitle("Opsi Ekspor Backup JSON")
                    .setMessage("Apakah Anda ingin menyertakan password & private key server di dalam berkas JSON? (API Key AI tidak pernah diekspor.)")
                    .setNegativeButton("Batal", null)
                    .setNeutralButton("Tanpa Kredensial (Aman)") { _, _ ->
                        onRequestExportBackup(false)
                    }
                    .setPositiveButton("Sertakan Kredensial") { _, _ ->
                        onRequestExportBackup(true)
                    }
                    .show()
            }
        )
        UiKit.addSpacer(row, ctx, widthDp = 8)
        row.addView(
            UiKit.makeButton(ctx, "Impor / Restore JSON", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = true) {
                onRequestImportBackup()
            }
        )
        card.addView(row)
        backupSectionHost.addView(card)
    }

    // ==================== 5. APP INFO ====================

    private fun renderInfoSection() {
        val versionName = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "2.0.0-wave5"
        } catch (_: Exception) {
            "2.0.0-wave5"
        }
        val dlDir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(ctx.filesDir, "downloads")
        val serverCount = prefs.getServers().size
        val ksOk = CryptoBox.isKeystoreAvailable()

        infoText.text = buildString {
            append("Paket: ").append(ctx.packageName).append('\n')
            append("Versi: ").append(versionName).append('\n')
            append("Server tersimpan: ").append(serverCount).append(" (")
                .append(prefs.getServerGroups().size).append(" grup)\n")
            append("Android Keystore AES-GCM: ").append(if (ksOk) "AKTIF" else "TIDAK TERSEDIA").append('\n')
            append("Folder unduhan SFTP:\n").append(dlDir.absolutePath).append("\n\n")
            append("Keamanan:\n")
            append("• Password, SSH PEM key, passphrase, dan AI API key (termasuk Custom) dienkripsi AES-256-GCM (Android Keystore).\n")
            append("• allowBackup=false; HTTP cleartext diaktifkan untuk dukungan Base URL Custom AI (dengan peringatan enkripsi), sementara OpenAI/Gemini/Claude tetap wajib HTTPS.\n")
            append("• Verifikasi host key TOFU aktif (peringatan & blokir bila berubah).\n")
            append("• Kompresi SSH dinonaktifkan (none) untuk kompatibilitas tanpa jzlib.")
        }
    }
}
