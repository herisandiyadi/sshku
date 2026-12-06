package id.sshku.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Toast
import id.sshku.app.data.AiTaskCodec
import id.sshku.app.data.AppPreferences
import id.sshku.app.model.AiCommandPlan
import id.sshku.app.model.AiHistoryEntry
import id.sshku.app.model.AiPlanStep
import id.sshku.app.model.AiProvider
import id.sshku.app.model.AiRiskLevel
import id.sshku.app.model.AiStepStatus
import id.sshku.app.model.AiTaskStatus
import id.sshku.app.model.ErrorKind
import id.sshku.app.model.HostKeyMismatch
import id.sshku.app.model.QuickCommand
import id.sshku.app.model.SshError
import id.sshku.app.model.SshResult
import id.sshku.app.model.TerminalHistoryEntry
import id.sshku.app.model.Tier
import id.sshku.app.service.AiAgentService
import id.sshku.app.service.AiCommandSafety
import id.sshku.app.service.AiSequentialEngine
import id.sshku.app.service.StepPrecheckResult
import id.sshku.app.ssh.AbortSignal
import id.sshku.app.ssh.SshClientManager
import id.sshku.app.tier.FeatureGate
import id.sshku.app.tier.TierPolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService

enum class TerminalMode {
    SHELL,
    AI_AGENT,
    AI_TASKS
}

class TerminalTabView(
    private val ctx: Context,
    private val prefs: AppPreferences,
    private val ssh: SshClientManager,
    private val aiService: AiAgentService,
    private val executor: ExecutorService,
    private val mainHandler: Handler,
    private val onNavigateToServers: () -> Unit,
    private val onNavigateToSettings: () -> Unit,
    private val onOpenPaywall: (Tier) -> Unit,
    private val onTrustHostKey: (HostKeyMismatch, () -> Unit) -> Unit
) {
    val root: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 8))
    }

    private val emptyHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val mainHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val modeSwitchRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val serverSubtitle = UiKit.makeText(ctx, "", 12f, UiKit.COLOR_TEXT_SECONDARY, mono = true)

    // ==================== SHELL MODE VIEWS ====================
    private val shellContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val commandInput = UiKit.makeInput(ctx, "Ketik perintah SSH, mis. uname -a")
    private val runBtn = UiKit.makeButton(ctx, "Jalankan", UiKit.COLOR_ACCENT_DARK, Color.WHITE) {
        executeShellCommand(commandInput.text.toString())
    }
    private val abortShellBtn = UiKit.makeButton(ctx, "Abort", UiKit.COLOR_RED, Color.WHITE, small = true) {
        activeShellAbort?.abort()
    }.apply { visibility = View.GONE }

    private val quickCmdRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val shellStatusHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val latestOutputBox = UiKit.makeText(
        ctx,
        "Belum ada perintah dijalankan. Ketik perintah di atas lalu tekan Jalankan.",
        12f,
        UiKit.COLOR_TEXT_PRIMARY,
        mono = true
    ).apply {
        maxLines = 7
        ellipsize = TextUtils.TruncateAt.END
    }
    private val latestMeta = UiKit.makeText(ctx, "Output Terakhir", 12f, UiKit.COLOR_ACCENT, bold = true)
    private val historyList = ListView(ctx).apply {
        divider = null
        dividerHeight = UiKit.dp(ctx, 8)
        isFastScrollEnabled = true
    }

    private var shellHistory: List<TerminalHistoryEntry> = emptyList()
    private var lastShellCommand: String = ""
    private var shellRunning = false
    private var activeShellAbort: AbortSignal? = null

    // ==================== AI AGENT MODE VIEWS ====================
    private val aiContainer = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }
    private val aiScrollContent = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val aiProviderBanner = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = UiKit.roundedBg(ctx, UiKit.COLOR_SURFACE, 10, UiKit.COLOR_BORDER, 1)
        val p = UiKit.dp(ctx, 10)
        setPadding(p, p, p, p)
    }
    private val aiPromptInput = UiKit.makeInput(
        ctx,
        "Instruksi bahasa alami (bisa multi-langkah), mis. 'cek disk, RAM, dan status docker'",
        singleLine = false
    ).apply { minLines = 2 }
    private val aiGenerateBtn = UiKit.makeButton(ctx, "Buat Rencana (AI)", UiKit.COLOR_PURPLE_BG, Color.WHITE) {
        generateAiPlan()
    }
    private val aiAbortBtn = UiKit.makeButton(ctx, "Abort Task", UiKit.COLOR_RED, Color.WHITE, small = true) {
        abortActiveAiTask()
    }.apply { visibility = View.GONE }

    private val aiStatusHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val aiPreviewHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val aiOutputHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val aiHistoryHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    // ==================== AI TASK LIST & DETAIL VIEWS ====================
    private val aiTasksContainer = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }
    private val aiTasksScrollContent = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val aiTaskSearchInput = UiKit.makeInput(ctx, "Cari riwayat tugas AI (prompt, server, command)…")
    private var aiTaskStatusFilter: AiTaskStatus? = null
    private var selectedAiTaskId: String? = null

    private var currentMode: TerminalMode = TerminalMode.SHELL
    private var currentPlan: AiCommandPlan? = null
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val dateTimeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

    private val historyAdapter = object : BaseAdapter() {
        override fun getCount(): Int = shellHistory.size
        override fun getItem(position: Int): TerminalHistoryEntry = shellHistory[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val item = shellHistory[position]
            val card = UiKit.makeCard(ctx, 10)

            val topRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(
                UiKit.makeText(ctx, "$ ${item.command}", 13f, UiKit.COLOR_ACCENT, bold = true, mono = true).apply {
                    layoutParams = UiKit.lpWeight(1f, horizontal = true)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            val badgeText = when {
                item.error != null -> "ERR"
                item.exitCode == 0 -> "exit 0"
                else -> "exit ${item.exitCode}"
            }
            val badgeBg = when {
                item.error != null -> UiKit.COLOR_RED_BG
                item.exitCode == 0 -> UiKit.COLOR_GREEN_BG
                else -> UiKit.COLOR_AMBER_BG
            }
            topRow.addView(UiKit.makeBadge(ctx, badgeText, badgeBg))
            card.addView(topRow)

            card.addView(
                UiKit.makeText(
                    ctx,
                    "${timeFmt.format(Date(item.timestampMs))} • ${item.serverName}",
                    11f,
                    UiKit.COLOR_TEXT_SECONDARY
                ).apply { setPadding(0, UiKit.dp(ctx, 2), 0, UiKit.dp(ctx, 4)) }
            )

            val preview = when {
                item.error != null -> item.error.cause
                item.stdout.isNotBlank() -> item.stdout.trim()
                item.stderr.isNotBlank() -> item.stderr.trim()
                else -> "(tanpa output)"
            }
            card.addView(
                UiKit.makeText(ctx, preview, 12f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            card.setOnClickListener { showHistoryDetailDialog(item) }
            return card
        }
    }

    init {
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(ctx, 6))
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = UiKit.lpWeight(1f, horizontal = true)
            addView(UiKit.makeText(ctx, "Terminal & AI Agent", 17f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
            addView(serverSubtitle)
        }
        header.addView(titleCol)
        header.addView(
            UiKit.makeButton(ctx, "Bersihkan", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_SECONDARY, small = true) {
                when (currentMode) {
                    TerminalMode.SHELL -> {
                        prefs.clearTerminalHistory()
                        shellHistory = emptyList()
                        historyAdapter.notifyDataSetChanged()
                        latestMeta.text = "Output Terakhir"
                        latestOutputBox.text = "Riwayat persisten dibersihkan."
                        shellStatusHost.removeAllViews()
                    }
                    TerminalMode.AI_AGENT -> {
                        prefs.clearAiHistory()
                        renderAiHistory()
                        Toast.makeText(ctx, "Riwayat command AI dibersihkan", Toast.LENGTH_SHORT).show()
                    }
                    TerminalMode.AI_TASKS -> {
                        AlertDialog.Builder(ctx)
                            .setTitle("Hapus Semua Tugas AI?")
                            .setMessage("Hapus seluruh riwayat tugas AI persisten?")
                            .setNegativeButton("Batal", null)
                            .setPositiveButton("Hapus Semua") { _, _ ->
                                prefs.clearAiTasks()
                                selectedAiTaskId = null
                                rebuildModeSwitch()
                                renderAiTasksScreen()
                                Toast.makeText(ctx, "Daftar tugas AI dibersihkan", Toast.LENGTH_SHORT).show()
                            }
                            .show()
                    }
                }
            }
        )
        root.addView(header)

        // Mode switcher
        val modeScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(modeSwitchRow)
        }
        mainHost.addView(modeScroll, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        // Build Shell container
        buildShellSection()
        mainHost.addView(shellContainer, UiKit.lpWeight(1f))

        // Build AI Agent container
        buildAiSection()
        mainHost.addView(aiContainer, UiKit.lpWeight(1f))

        // Build AI Task List & Detail container
        buildAiTasksSection()
        mainHost.addView(aiTasksContainer, UiKit.lpWeight(1f))

        root.addView(emptyHost, UiKit.lpMatchWrap())
        root.addView(mainHost, UiKit.lpWeight(1f))

        refreshHeader()
    }

    private fun buildShellSection() {
        val inputRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        inputRow.addView(commandInput, UiKit.lpWeight(1f, horizontal = true))
        UiKit.addSpacer(inputRow, ctx, widthDp = 6)
        inputRow.addView(runBtn)
        UiKit.addSpacer(inputRow, ctx, widthDp = 4)
        inputRow.addView(abortShellBtn)
        shellContainer.addView(inputRow, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        val quickScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(quickCmdRow)
        }
        shellContainer.addView(quickScroll, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        shellContainer.addView(shellStatusHost, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))

        val consoleCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundedBg(ctx, UiKit.COLOR_CONSOLE_BG, 10, UiKit.COLOR_BORDER, 1)
            val p = UiKit.dp(ctx, 10)
            setPadding(p, p, p, p)
        }
        val consoleHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        consoleHeader.addView(latestMeta, UiKit.lpWeight(1f, horizontal = true))
        consoleHeader.addView(
            UiKit.makeButton(ctx, "Salin", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                UiKit.copyToClipboard(ctx, "SSHKU Terminal", latestOutputBox.text.toString())
            }
        )
        consoleCard.addView(consoleHeader)
        consoleCard.addView(latestOutputBox.apply { setPadding(0, UiKit.dp(ctx, 6), 0, 0) })
        consoleCard.setOnClickListener { shellHistory.firstOrNull()?.let { showHistoryDetailDialog(it) } }
        shellContainer.addView(consoleCard, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        shellContainer.addView(
            UiKit.makeText(ctx, "Riwayat Perintah Persisten (ketuk item untuk detail)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true).apply {
                setPadding(0, 0, 0, UiKit.dp(ctx, 6))
            }
        )
        historyList.adapter = historyAdapter
        shellContainer.addView(historyList, UiKit.lpWeight(1f))
    }

    private fun buildAiSection() {
        val scroll = ScrollView(ctx).apply {
            addView(aiScrollContent)
        }
        aiContainer.addView(scroll, UiKit.lpWeight(1f))
    }

    private fun buildAiTasksSection() {
        aiTaskSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (currentMode == TerminalMode.AI_TASKS && selectedAiTaskId == null) {
                    renderAiTasksScreen()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        val scroll = ScrollView(ctx).apply {
            addView(aiTasksScrollContent)
        }
        aiTasksContainer.addView(scroll, UiKit.lpWeight(1f))
    }

    fun switchMode(mode: TerminalMode) {
        currentMode = mode
        rebuildModeSwitch()
        shellContainer.visibility = if (mode == TerminalMode.SHELL) View.VISIBLE else View.GONE
        aiContainer.visibility = if (mode == TerminalMode.AI_AGENT) View.VISIBLE else View.GONE
        aiTasksContainer.visibility = if (mode == TerminalMode.AI_TASKS) View.VISIBLE else View.GONE

        when (mode) {
            TerminalMode.SHELL -> {
                refreshQuickCommands()
                loadPersistentHistory()
            }
            TerminalMode.AI_AGENT -> {
                renderAiScreen()
            }
            TerminalMode.AI_TASKS -> {
                renderAiTasksScreen()
            }
        }
    }

    fun refreshHeader() {
        val server = prefs.getSelectedServer()
        emptyHost.removeAllViews()
        if (server == null) {
            serverSubtitle.text = "Belum ada server aktif"
            emptyHost.visibility = View.VISIBLE
            mainHost.visibility = View.GONE
            emptyHost.addView(
                UiKit.makeEmptyState(
                    ctx,
                    "Pilih atau Tambah Server",
                    "Terminal & AI Agent membutuhkan server SSH aktif untuk menjalankan perintah.",
                    "Buka Daftar Server"
                ) { onNavigateToServers() }
            )
            return
        }
        serverSubtitle.text = "${server.name} (${server.displayEndpoint()})"
        emptyHost.visibility = View.GONE
        mainHost.visibility = View.VISIBLE
        rebuildModeSwitch()
        refreshQuickCommands()
        loadPersistentHistory()
        when (currentMode) {
            TerminalMode.AI_AGENT -> renderAiScreen()
            TerminalMode.AI_TASKS -> renderAiTasksScreen()
            else -> {}
        }
    }

    private fun rebuildModeSwitch() {
        modeSwitchRow.removeAllViews()
        val hasPremium = TierPolicy.isAiAgentAllowed(prefs.getTier())
        val taskCount = prefs.getAiTasks().size
        modeSwitchRow.addView(
            UiKit.makeChip(ctx, "Terminal Exec", currentMode == TerminalMode.SHELL) {
                switchMode(TerminalMode.SHELL)
            }
        )
        UiKit.addSpacer(modeSwitchRow, ctx, widthDp = 6)
        modeSwitchRow.addView(
            UiKit.makeChip(
                ctx,
                if (hasPremium) "AI Agent" else "AI Agent [Prem]",
                currentMode == TerminalMode.AI_AGENT
            ) {
                switchMode(TerminalMode.AI_AGENT)
            }
        )
        UiKit.addSpacer(modeSwitchRow, ctx, widthDp = 6)
        modeSwitchRow.addView(
            UiKit.makeChip(
                ctx,
                "Tugas AI ($taskCount)",
                currentMode == TerminalMode.AI_TASKS
            ) {
                selectedAiTaskId = null
                switchMode(TerminalMode.AI_TASKS)
            }
        )
    }

    // ==================== QUICK COMMANDS (SAVED + EDITABLE) ====================

    private fun refreshQuickCommands() {
        quickCmdRow.removeAllViews()
        val commands = prefs.getQuickCommands()
        for (qc in commands) {
            val btn = UiKit.makeButton(ctx, qc.label, UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_SECONDARY, small = true) {
                commandInput.setText(qc.command)
                commandInput.setSelection(qc.command.length)
                executeShellCommand(qc.command)
            }
            btn.setOnLongClickListener {
                showQuickCommandFormDialog(qc)
                true
            }
            quickCmdRow.addView(btn)
            UiKit.addSpacer(quickCmdRow, ctx, widthDp = 6)
        }
        quickCmdRow.addView(
            UiKit.makeButton(ctx, "+ Quick Cmd", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                showQuickCommandFormDialog(null)
            }
        )
        UiKit.addSpacer(quickCmdRow, ctx, widthDp = 6)
        quickCmdRow.addView(
            UiKit.makeButton(ctx, "Kelola", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
                showManageQuickCommandsDialog()
            }
        )
    }

    private fun showQuickCommandFormDialog(existing: QuickCommand?) {
        val labelInput = UiKit.makeInput(ctx, "Label tombol, mis. Cek Nginx", existing?.label ?: "")
        val cmdInput = UiKit.makeInput(ctx, "Perintah, mis. systemctl status nginx", existing?.command ?: "")
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Label", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(labelInput, UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx))
            addView(UiKit.makeText(ctx, "Perintah SSH", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(cmdInput, UiKit.lpMatchWrap())
        }
        val b = AlertDialog.Builder(ctx)
            .setTitle(if (existing == null) "Tambah Quick Command" else "Ubah Quick Command")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Simpan") { _, _ ->
                val cmd = cmdInput.text.toString().trim()
                if (cmd.isEmpty()) {
                    Toast.makeText(ctx, "Perintah tidak boleh kosong", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                prefs.saveQuickCommand(
                    QuickCommand(
                        id = existing?.id ?: "",
                        label = labelInput.text.toString().trim().ifBlank { cmd },
                        command = cmd
                    )
                )
                refreshQuickCommands()
            }
        if (existing != null) {
            b.setNeutralButton("Hapus") { _, _ ->
                prefs.deleteQuickCommand(existing.id)
                refreshQuickCommands()
            }
        }
        b.show()
    }

    private fun showManageQuickCommandsDialog() {
        val list = prefs.getQuickCommands()
        val labels = list.map { "${it.label}  ($ ${it.command})" }.toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle("Kelola Quick Commands (ketuk untuk ubah/hapus)")
            .setItems(labels) { _, which -> showQuickCommandFormDialog(list[which]) }
            .setPositiveButton("+ Tambah") { _, _ -> showQuickCommandFormDialog(null) }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun loadPersistentHistory() {
        shellHistory = prefs.getTerminalHistory()
        historyAdapter.notifyDataSetChanged()
        shellHistory.firstOrNull()?.let { latest ->
            latestMeta.text = if (latest.error != null) {
                "$ ${latest.command}  [ERR]"
            } else {
                "$ ${latest.command}  [exit ${latest.exitCode}]"
            }
            latestOutputBox.text = if (latest.error != null) {
                latest.error.cause
            } else {
                formatCombinedOutput(latest.stdout, latest.stderr)
            }
        }
    }

    private fun executeShellCommand(rawCmd: String) {
        val server = prefs.getSelectedServer() ?: return
        val cmd = rawCmd.trim()
        if (cmd.isEmpty() || shellRunning) return

        lastShellCommand = cmd
        shellRunning = true
        runBtn.isEnabled = false
        abortShellBtn.visibility = View.VISIBLE
        val signal = AbortSignal()
        activeShellAbort = signal
        shellStatusHost.removeAllViews()
        shellStatusHost.addView(UiKit.makeLoadingView(ctx, "Menjalankan '$cmd' di ${server.name}…"))

        executor.execute {
            val result = ssh.exec(server, cmd, abortSignal = signal)
            mainHandler.post {
                shellRunning = false
                activeShellAbort = null
                runBtn.isEnabled = true
                abortShellBtn.visibility = View.GONE
                shellStatusHost.removeAllViews()

                when (result) {
                    is SshResult.Success -> {
                        val out = result.data
                        val entry = TerminalHistoryEntry(
                            timestampMs = System.currentTimeMillis(),
                            serverId = server.id,
                            serverName = server.name,
                            command = cmd,
                            stdout = out.stdout,
                            stderr = out.stderr,
                            exitCode = out.exitCode
                        )
                        prefs.addTerminalHistoryEntry(entry)
                        loadPersistentHistory()
                    }
                    is SshResult.Failure -> {
                        val err = result.error
                        val entry = TerminalHistoryEntry(
                            timestampMs = System.currentTimeMillis(),
                            serverId = server.id,
                            serverName = server.name,
                            command = cmd,
                            stdout = "",
                            stderr = "",
                            exitCode = null,
                            error = err
                        )
                        prefs.addTerminalHistoryEntry(entry)
                        loadPersistentHistory()
                        shellStatusHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                err,
                                onRetry = { executeShellCommand(lastShellCommand) },
                                onTrustHostKey = { m -> onTrustHostKey(m) { executeShellCommand(lastShellCommand) } }
                            )
                        )
                    }
                }
            }
        }
    }

    // ==================== AI AGENT TERMINAL (PREMIUM, BYOK) ====================

    private fun renderAiScreen() {
        aiScrollContent.removeAllViews()
        val tier = prefs.getTier()
        if (!TierPolicy.isAiAgentAllowed(tier)) {
            aiScrollContent.addView(UiKit.makeTierLockCard(ctx, FeatureGate.AI_AGENT_TERMINAL, tier, onOpenPaywall))
            return
        }

        val provider = prefs.getAiProvider()
        val model = prefs.getAiModel(provider)
        val hasKey = prefs.hasAiApiKey(provider)
        val customBaseUrl = if (provider == AiProvider.CUSTOM) prefs.getAiCustomBaseUrl() else ""
        val customUrlCheck = if (provider == AiProvider.CUSTOM) {
            AiAgentService.validateAndNormalizeCustomBaseUrl(customBaseUrl)
        } else {
            null
        }

        aiProviderBanner.removeAllViews()
        val infoCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = UiKit.lpWeight(1f, horizontal = true)
            val modelDisplay = model.ifBlank { "model belum diatur" }
            addView(
                UiKit.makeText(
                    ctx,
                    "Provider: ${provider.label} ($modelDisplay)",
                    13f,
                    UiKit.COLOR_TEXT_PRIMARY,
                    bold = true
                )
            )
            val (subText, subColor) = if (provider == AiProvider.CUSTOM) {
                val modelOk = AiAgentService.validateCustomModel(model).isValid
                when {
                    customUrlCheck == null || !customUrlCheck.isValid || !modelOk ->
                        "Custom API belum lengkap (butuh Base URL valid & nama model) — ketuk Atur AI" to UiKit.COLOR_AMBER
                    customUrlCheck.isCleartextHttp ->
                        "⚠ HTTP Tanpa Enkripsi (${customUrlCheck.hostDisplay}) • ${if (hasKey) "API key terkirim tanpa enkripsi!" else "Tanpa API key (koneksi tanpa enkripsi)"}" to UiKit.COLOR_AMBER
                    else ->
                        "Endpoint: ${customUrlCheck.hostDisplay} • ${if (hasKey) "API Key terenkripsi Keystore" else "Tanpa API key (opsional)"}" to UiKit.COLOR_GREEN
                }
            } else {
                if (hasKey) {
                    "API Key terkonfigurasi lokal (terenkripsi Keystore, tidak ke log)" to UiKit.COLOR_GREEN
                } else {
                    "API Key belum diatur — ketuk Atur AI untuk memasukkan kunci BYOK" to UiKit.COLOR_AMBER
                }
            }
            addView(UiKit.makeText(ctx, subText, 11.5f, subColor))
        }
        aiProviderBanner.addView(infoCol)
        aiProviderBanner.addView(
            UiKit.makeButton(ctx, "Atur AI", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
                onNavigateToSettings()
            }
        )
        aiScrollContent.addView(aiProviderBanner, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        if (provider == AiProvider.CUSTOM && customUrlCheck?.isValid == true && customUrlCheck.isCleartextHttp) {
            val httpWarnCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = UiKit.roundedBg(ctx, UiKit.COLOR_AMBER_BG, 8, UiKit.COLOR_AMBER, 1)
                val p = UiKit.dp(ctx, 8)
                setPadding(p, p, p, p)
                addView(
                    UiKit.makeText(
                        ctx,
                        "⚠ ${customUrlCheck.warningMessage}",
                        11.5f,
                        UiKit.COLOR_AMBER,
                        bold = true
                    )
                )
            }
            aiScrollContent.addView(httpWarnCard, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        }

        // Safety reminder note
        aiScrollContent.addView(
            UiKit.makeText(
                ctx,
                "Mode Aman Sequential: rencana multi-langkah dijalankan berurutan, preview & konfirmasi eksplisit per langkah, berhenti saat gagal, blocklist aktif tiap langkah.",
                11.5f,
                UiKit.COLOR_TEXT_SECONDARY
            ).apply { setPadding(0, 0, 0, UiKit.dp(ctx, 8)) }
        )

        (aiPromptInput.parent as? ViewGroup)?.removeView(aiPromptInput)
        aiScrollContent.addView(aiPromptInput, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        val actionRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        (aiGenerateBtn.parent as? ViewGroup)?.removeView(aiGenerateBtn)
        (aiAbortBtn.parent as? ViewGroup)?.removeView(aiAbortBtn)
        actionRow.addView(aiGenerateBtn)
        UiKit.addSpacer(actionRow, ctx, widthDp = 6)
        actionRow.addView(
            UiKit.makeButton(ctx, "Daftar Tugas (${prefs.getAiTasks().size})", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
                selectedAiTaskId = null
                switchMode(TerminalMode.AI_TASKS)
            }
        )
        UiKit.addSpacer(actionRow, ctx, widthDp = 6)
        actionRow.addView(aiAbortBtn)
        aiScrollContent.addView(actionRow, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        (aiStatusHost.parent as? ViewGroup)?.removeView(aiStatusHost)
        (aiPreviewHost.parent as? ViewGroup)?.removeView(aiPreviewHost)
        (aiOutputHost.parent as? ViewGroup)?.removeView(aiOutputHost)
        (aiHistoryHost.parent as? ViewGroup)?.removeView(aiHistoryHost)

        aiScrollContent.addView(aiStatusHost, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        aiScrollContent.addView(aiPreviewHost, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        aiScrollContent.addView(aiOutputHost, UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx))

        aiScrollContent.addView(
            UiKit.makeText(ctx, "Riwayat Eksekusi AI Terbaru (API key tidak pernah disimpan)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true).apply {
                setPadding(0, 0, 0, UiKit.dp(ctx, 6))
            }
        )
        aiScrollContent.addView(aiHistoryHost, UiKit.lpMatchWrap(bottomDp = 16, ctx = ctx))

        updateAiRunningControls()
        renderAiPlanWorkspace()
        renderAiHistory()
    }

    private fun updateAiRunningControls() {
        val server = prefs.getSelectedServer()
        val running = server != null && aiService.isTaskRunning(server.id)
        aiGenerateBtn.isEnabled = !running
        aiAbortBtn.visibility = if (running) View.VISIBLE else View.GONE
    }

    private fun abortActiveAiTask() {
        val server = prefs.getSelectedServer() ?: return
        if (aiService.abortTask(server.id)) {
            currentPlan?.let { plan ->
                val aborted = AiSequentialEngine.abortPlan(plan, "Task AI dihentikan (Aborted) oleh pengguna.")
                currentPlan = aborted
                prefs.upsertAiTask(aborted)
            }
            Toast.makeText(ctx, "Task AI dihentikan (Aborted)", Toast.LENGTH_SHORT).show()
            updateAiRunningControls()
            rebuildModeSwitch()
            renderAiPlanWorkspace()
        }
    }

    private fun generateAiPlan() {
        val server = prefs.getSelectedServer() ?: return
        val provider = prefs.getAiProvider()
        val model = prefs.getAiModel(provider)
        val apiKey = prefs.getAiApiKey(provider)
        val customBaseUrl = if (provider == AiProvider.CUSTOM) prefs.getAiCustomBaseUrl() else ""
        val prompt = aiPromptInput.text.toString().trim()

        if (prompt.isEmpty()) {
            aiPromptInput.error = "Tuliskan instruksi terlebih dahulu"
            return
        }
        if (provider == AiProvider.CUSTOM) {
            val urlCheck = AiAgentService.validateAndNormalizeCustomBaseUrl(customBaseUrl)
            val modelCheck = AiAgentService.validateCustomModel(model)
            if (!urlCheck.isValid || !modelCheck.isValid) {
                aiStatusHost.removeAllViews()
                aiStatusHost.addView(
                    UiKit.makeErrorCard(
                        ctx,
                        SshError(
                            kind = ErrorKind.AI_CONFIG_ERROR,
                            title = "Konfigurasi Custom AI Belum Lengkap",
                            cause = if (!urlCheck.isValid) urlCheck.errorMessage else modelCheck.errorMessage
                        ),
                        onRetry = { onNavigateToSettings() }
                    )
                )
                return
            }
        } else if (apiKey.isEmpty()) {
            aiStatusHost.removeAllViews()
            aiStatusHost.addView(
                UiKit.makeErrorCard(
                    ctx,
                    SshError(
                        kind = ErrorKind.AI_CONFIG_ERROR,
                        title = "API Key ${provider.label} Belum Diatur",
                        cause = "Masukkan API key ${provider.label} di tab Pengaturan sebelum menggunakan AI Agent."
                    ),
                    onRetry = { onNavigateToSettings() }
                )
            )
            return
        }
        if (aiService.isTaskRunning(server.id)) {
            Toast.makeText(ctx, "Masih ada task AI berjalan di ${server.name}. Tekan Abort terlebih dahulu.", Toast.LENGTH_LONG).show()
            return
        }

        currentPlan = null
        aiPreviewHost.removeAllViews()
        aiOutputHost.removeAllViews()
        aiStatusHost.removeAllViews()
        aiStatusHost.addView(UiKit.makeLoadingView(ctx, "Menyusun rencana langkah dari ${provider.label} ($model)…"))
        aiGenerateBtn.isEnabled = false
        aiAbortBtn.visibility = View.VISIBLE

        executor.execute {
            val res = aiService.generateCommandPlan(server, provider, model, apiKey, prompt, customBaseUrl)
            mainHandler.post {
                aiStatusHost.removeAllViews()
                updateAiRunningControls()
                when (res) {
                    is SshResult.Success -> {
                        val plan = res.data
                        currentPlan = plan
                        prefs.upsertAiTask(plan)
                        rebuildModeSwitch()
                        for (step in plan.steps) {
                            if (step.safety.isBlocked) {
                                prefs.addAiHistoryEntry(
                                    AiHistoryEntry(
                                        timestampMs = System.currentTimeMillis(),
                                        serverId = server.id,
                                        serverName = server.name,
                                        provider = provider.label,
                                        prompt = prompt,
                                        command = step.command,
                                        riskLevel = step.safety.riskLevel,
                                        blocked = true,
                                        executed = false,
                                        outputPreview = step.safety.reason
                                    )
                                )
                            }
                        }
                        renderAiPlanWorkspace()
                        renderAiHistory()
                    }
                    is SshResult.Failure -> {
                        aiStatusHost.addView(
                            UiKit.makeErrorCard(ctx, res.error) { generateAiPlan() }
                        )
                    }
                }
            }
        }
    }

    private fun renderAiPlanWorkspace() {
        aiPreviewHost.removeAllViews()
        val plan = currentPlan ?: return

        val headerCard = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(
                ctx,
                "Rencana Sequential (${plan.completedStepsCount()}/${plan.steps.size} langkah)",
                14f,
                UiKit.COLOR_TEXT_PRIMARY,
                bold = true
            ).apply { layoutParams = UiKit.lpWeight(1f, horizontal = true) }
        )
        val (statusBg, statusFg) = taskStatusColors(plan.status)
        top.addView(UiKit.makeBadge(ctx, plan.status.label, statusBg, statusFg))
        headerCard.addView(top)

        headerCard.addView(
            UiKit.makeText(ctx, plan.summary, 12.5f, UiKit.COLOR_TEXT_SECONDARY).apply {
                setPadding(0, UiKit.dp(ctx, 6), 0, 0)
            }
        )
        if (plan.haltedReason.isNotBlank()) {
            headerCard.addView(
                UiKit.makeText(ctx, "Berhenti: ${plan.haltedReason}", 12f, 0xFFFCA5A5.toInt(), bold = true).apply {
                    setPadding(0, UiKit.dp(ctx, 6), 0, 0)
                }
            )
        }

        val headerBtns = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 8), 0, 0)
        }
        headerBtns.addView(
            UiKit.makeButton(ctx, "Detail Tugas", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
                selectedAiTaskId = plan.id
                switchMode(TerminalMode.AI_TASKS)
            }
        )
        if (plan.status == AiTaskStatus.PLANNED || plan.status == AiTaskStatus.IN_PROGRESS) {
            UiKit.addSpacer(headerBtns, ctx, widthDp = 8)
            headerBtns.addView(
                UiKit.makeButton(ctx, "Batalkan Rencana", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                    val aborted = AiSequentialEngine.abortPlan(plan)
                    currentPlan = aborted
                    prefs.upsertAiTask(aborted)
                    rebuildModeSwitch()
                    renderAiPlanWorkspace()
                }
            )
        } else {
            UiKit.addSpacer(headerBtns, ctx, widthDp = 8)
            headerBtns.addView(
                UiKit.makeButton(ctx, "Tutup Rencana", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_SECONDARY, small = true) {
                    currentPlan = null
                    aiPreviewHost.removeAllViews()
                }
            )
        }
        headerCard.addView(headerBtns)
        aiPreviewHost.addView(headerCard, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        val planActive = plan.status == AiTaskStatus.PLANNED || plan.status == AiTaskStatus.IN_PROGRESS
        for ((idx, step) in plan.steps.withIndex()) {
            val isCurrentInteractive = planActive && idx == plan.currentStepIndex &&
                (step.status == AiStepStatus.PENDING || step.status == AiStepStatus.BLOCKED)
            val card = if (isCurrentInteractive) {
                renderActiveSequentialStepCard(plan, idx, step)
            } else {
                renderStaticSequentialStepCard(step, plan.steps.size, idx > plan.currentStepIndex && planActive)
            }
            aiPreviewHost.addView(card, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        }
    }

    private fun renderActiveSequentialStepCard(plan: AiCommandPlan, stepIdx: Int, step: AiPlanStep): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundedBg(ctx, UiKit.COLOR_SURFACE, 12, UiKit.COLOR_ACCENT, 2)
            val p = UiKit.dp(ctx, 12)
            setPadding(p, p, p, p)
        }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(
                ctx,
                "Langkah ${step.index}/${plan.steps.size}: ${step.title}",
                13.5f,
                UiKit.COLOR_TEXT_PRIMARY,
                bold = true
            ).apply { layoutParams = UiKit.lpWeight(1f, horizontal = true) }
        )
        val riskBadge = UiKit.makeBadge(ctx, "", UiKit.COLOR_SURFACE_ALT, Color.WHITE)
        top.addView(riskBadge)
        card.addView(top)

        if (step.explanation.isNotBlank()) {
            card.addView(
                UiKit.makeText(ctx, step.explanation, 12f, UiKit.COLOR_TEXT_SECONDARY).apply {
                    setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 6))
                }
            )
        }

        val editableCmd = UiKit.makeInput(ctx, "Perintah SSH langkah ${step.index}", step.command, singleLine = false).apply {
            minLines = 2
        }
        val safetyBanner = UiKit.makeText(ctx, "", 11.5f, UiKit.COLOR_AMBER, bold = true).apply {
            setPadding(0, UiKit.dp(ctx, 6), 0, UiKit.dp(ctx, 8))
        }
        val confirmExecBtn = UiKit.makeButton(
            ctx,
            "Konfirmasi & Jalankan (${step.index}/${plan.steps.size})",
            UiKit.COLOR_GREEN_BG,
            UiKit.COLOR_GREEN
        ) {}

        fun applySafetyUi(cmdText: String) {
            val s = AiCommandSafety.assess(cmdText)
            when (s.riskLevel) {
                AiRiskLevel.SAFE -> {
                    riskBadge.text = "SAFE"
                    riskBadge.background = UiKit.roundedBg(ctx, UiKit.COLOR_GREEN_BG, 20)
                    riskBadge.setTextColor(UiKit.COLOR_GREEN)
                    safetyBanner.setTextColor(UiKit.COLOR_GREEN)
                }
                AiRiskLevel.CAUTION -> {
                    riskBadge.text = "CAUTION"
                    riskBadge.background = UiKit.roundedBg(ctx, UiKit.COLOR_AMBER_BG, 20)
                    riskBadge.setTextColor(UiKit.COLOR_AMBER)
                    safetyBanner.setTextColor(UiKit.COLOR_AMBER)
                }
                AiRiskLevel.DANGEROUS -> {
                    riskBadge.text = if (s.isBlocked) "DIBLOKIR" else "DANGEROUS"
                    riskBadge.background = UiKit.roundedBg(ctx, UiKit.COLOR_RED_BG, 20)
                    riskBadge.setTextColor(0xFFFCA5A5.toInt())
                    safetyBanner.setTextColor(0xFFFCA5A5.toInt())
                }
            }
            safetyBanner.text = if (s.isBlocked) {
                "BLOCKLIST AKTIF: ${s.reason}"
            } else {
                "Analisis Risiko (${s.riskLevel.label}): ${s.reason}"
            }
            confirmExecBtn.isEnabled = !s.isBlocked
            confirmExecBtn.alpha = if (s.isBlocked) 0.4f else 1f
            confirmExecBtn.setOnClickListener {
                confirmAndExecutePlanStep(plan, stepIdx, editableCmd.text.toString().trim())
            }
        }

        editableCmd.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applySafetyUi(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        card.addView(editableCmd, UiKit.lpMatchWrap())
        card.addView(safetyBanner, UiKit.lpMatchWrap())

        val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(confirmExecBtn)
        UiKit.addSpacer(btnRow, ctx, widthDp = 8)
        btnRow.addView(
            UiKit.makeButton(ctx, "Salin", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                UiKit.copyToClipboard(ctx, "AI Step Command", editableCmd.text.toString())
            }
        )
        card.addView(btnRow)

        applySafetyUi(step.command)
        return card
    }

    private fun renderStaticSequentialStepCard(step: AiPlanStep, totalSteps: Int, waitingPrevious: Boolean): View {
        val card = UiKit.makeCard(ctx, 10)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(
                ctx,
                "Langkah ${step.index}/$totalSteps: ${step.title}",
                13f,
                UiKit.COLOR_TEXT_PRIMARY,
                bold = true
            ).apply { layoutParams = UiKit.lpWeight(1f, horizontal = true) }
        )
        val (sBg, sFg) = stepStatusColors(step.status)
        val badgeLabel = when {
            waitingPrevious && step.status == AiStepStatus.PENDING -> "Antre"
            step.status == AiStepStatus.SUCCESS && step.exitCode != null -> "OK (exit ${step.exitCode})"
            step.status == AiStepStatus.FAILED && step.exitCode != null -> "Gagal (exit ${step.exitCode})"
            else -> step.status.label
        }
        top.addView(UiKit.makeBadge(ctx, badgeLabel, sBg, sFg))
        card.addView(top)

        card.addView(
            UiKit.makeText(ctx, "$ ${step.command}", 12f, UiKit.COLOR_ACCENT, mono = true).apply {
                setPadding(0, UiKit.dp(ctx, 4), 0, 0)
            }
        )
        val riskLabel = if (step.safety.isBlocked) "DIBLOKIR (${step.safety.reason})" else "Risiko: ${step.safety.riskLevel.label}"
        card.addView(
            UiKit.makeText(
                ctx,
                riskLabel,
                11f,
                if (step.safety.isBlocked) 0xFFFCA5A5.toInt() else UiKit.COLOR_TEXT_SECONDARY
            ).apply { setPadding(0, UiKit.dp(ctx, 2), 0, 0) }
        )
        if (step.outputSummary.isNotBlank()) {
            card.addView(
                UiKit.makeText(ctx, step.outputSummary, 11f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
                    maxLines = 4
                    ellipsize = TextUtils.TruncateAt.END
                    background = UiKit.roundedBg(ctx, UiKit.COLOR_CONSOLE_BG, 6)
                    val p = UiKit.dp(ctx, 6)
                    setPadding(p, p, p, p)
                },
                UiKit.lpMatchWrap(topDp = 6, ctx = ctx)
            )
        }
        if (step.errorMessage.isNotBlank()) {
            card.addView(
                UiKit.makeText(ctx, step.errorMessage, 11.5f, 0xFFFCA5A5.toInt()).apply {
                    setPadding(0, UiKit.dp(ctx, 4), 0, 0)
                }
            )
        }
        return card
    }

    private fun confirmAndExecutePlanStep(plan: AiCommandPlan, stepIdx: Int, finalCmd: String) {
        val server = prefs.getSelectedServer() ?: return
        when (val check = AiSequentialEngine.precheckStepForExecution(plan, stepIdx, finalCmd)) {
            is StepPrecheckResult.InvalidState -> {
                Toast.makeText(ctx, check.reason, Toast.LENGTH_LONG).show()
                return
            }
            is StepPrecheckResult.Blocked -> {
                currentPlan = check.updatedPlan
                prefs.upsertAiTask(check.updatedPlan)
                rebuildModeSwitch()
                renderAiPlanWorkspace()
                Toast.makeText(ctx, check.safety.reason, Toast.LENGTH_LONG).show()
                return
            }
            is StepPrecheckResult.Allowed -> {
                val safety = check.safety
                val step = plan.steps[stepIdx]
                AlertDialog.Builder(ctx)
                    .setTitle("Konfirmasi Langkah ${step.index}/${plan.steps.size} [${safety.riskLevel.label}]")
                    .setMessage(
                        "Server: ${server.name} (${server.displayEndpoint()})\n" +
                            "Langkah: ${step.title}\n" +
                            "Risiko: ${safety.riskLevel.label} — ${safety.reason}\n\n" +
                            "Jalankan perintah berikut?\n\n$ $finalCmd"
                    )
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Ya, Jalankan") { _, _ ->
                        executeApprovedPlanStep(plan, stepIdx, finalCmd)
                    }
                    .show()
            }
        }
    }

    private fun executeApprovedPlanStep(plan: AiCommandPlan, stepIdx: Int, finalCmd: String) {
        val server = prefs.getSelectedServer() ?: return
        if (aiService.isTaskRunning(server.id)) {
            Toast.makeText(ctx, "Task lain sedang berjalan di ${server.name}. Tekan Abort dulu.", Toast.LENGTH_LONG).show()
            return
        }
        val runningPlan = AiSequentialEngine.markStepRunning(plan, stepIdx, finalCmd)
        currentPlan = runningPlan
        prefs.upsertAiTask(runningPlan)

        val step = runningPlan.steps[stepIdx]
        aiOutputHost.removeAllViews()
        aiStatusHost.removeAllViews()
        aiStatusHost.addView(
            UiKit.makeLoadingView(ctx, "Menjalankan langkah ${step.index}/${runningPlan.steps.size} di ${server.name}…")
        )
        aiGenerateBtn.isEnabled = false
        aiAbortBtn.visibility = View.VISIBLE
        renderAiPlanWorkspace()

        executor.execute {
            val res = aiService.executeConfirmedCommand(server, finalCmd)
            mainHandler.post {
                aiStatusHost.removeAllViews()
                updateAiRunningControls()
                val updatedPlan = AiSequentialEngine.applyStepResult(runningPlan, stepIdx, finalCmd, res)
                currentPlan = updatedPlan
                prefs.upsertAiTask(updatedPlan)
                rebuildModeSwitch()

                val safety = AiCommandSafety.assess(finalCmd)
                when (res) {
                    is SshResult.Success -> {
                        val out = res.data
                        val formatted = formatCombinedOutput(out.stdout, out.stderr)
                        prefs.addAiHistoryEntry(
                            AiHistoryEntry(
                                timestampMs = System.currentTimeMillis(),
                                serverId = server.id,
                                serverName = server.name,
                                provider = updatedPlan.provider.label,
                                prompt = "${updatedPlan.prompt} [Langkah ${step.index}/${updatedPlan.steps.size}]",
                                command = finalCmd,
                                riskLevel = safety.riskLevel,
                                blocked = false,
                                executed = true,
                                exitCode = out.exitCode,
                                outputPreview = formatted.take(600)
                            )
                        )
                        val outCard = LinearLayout(ctx).apply {
                            orientation = LinearLayout.VERTICAL
                            background = UiKit.roundedBg(ctx, UiKit.COLOR_CONSOLE_BG, 10, UiKit.COLOR_BORDER, 1)
                            val p = UiKit.dp(ctx, 10)
                            setPadding(p, p, p, p)
                            val titleColor = if (out.exitCode == 0) UiKit.COLOR_GREEN else 0xFFFCA5A5.toInt()
                            addView(
                                UiKit.makeText(
                                    ctx,
                                    "Langkah ${step.index}/${updatedPlan.steps.size}: $ $finalCmd  [exit ${out.exitCode}]",
                                    12f,
                                    titleColor,
                                    bold = true,
                                    mono = true
                                )
                            )
                            addView(UiKit.makeText(ctx, formatted, 11.5f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
                                setTextIsSelectable(true)
                                setPadding(0, UiKit.dp(ctx, 6), 0, 0)
                            })
                        }
                        aiOutputHost.addView(outCard)
                    }
                    is SshResult.Failure -> {
                        prefs.addAiHistoryEntry(
                            AiHistoryEntry(
                                timestampMs = System.currentTimeMillis(),
                                serverId = server.id,
                                serverName = server.name,
                                provider = updatedPlan.provider.label,
                                prompt = "${updatedPlan.prompt} [Langkah ${step.index}/${updatedPlan.steps.size}]",
                                command = finalCmd,
                                riskLevel = safety.riskLevel,
                                blocked = res.error.kind == ErrorKind.AI_BLOCKED,
                                executed = false,
                                outputPreview = res.error.cause
                            )
                        )
                        aiOutputHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                res.error,
                                onRetry = {
                                    // Retry resets only if user explicitly triggers retry on a transient failure
                                    executeApprovedPlanStep(plan, stepIdx, finalCmd)
                                },
                                onTrustHostKey = { m -> onTrustHostKey(m) { executeApprovedPlanStep(plan, stepIdx, finalCmd) } }
                            )
                        )
                    }
                }
                renderAiPlanWorkspace()
                renderAiHistory()
            }
        }
    }

    // ==================== AI TASK LIST & TASK DETAIL SCREENS ====================

    private fun renderAiTasksScreen() {
        aiTasksScrollContent.removeAllViews()
        val taskId = selectedAiTaskId
        if (taskId != null) {
            val found = prefs.getAiTaskById(taskId)
            if (found != null) {
                renderAiTaskDetail(found)
                return
            } else {
                selectedAiTaskId = null
            }
        }

        val allTasks = prefs.getAiTasks()
        aiTasksScrollContent.addView(
            UiKit.makeText(ctx, "Daftar Tugas AI Persisten", 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true)
        )
        aiTasksScrollContent.addView(
            UiKit.makeText(
                ctx,
                "Menyimpan prompt, rencana langkah, status, dan output ringkas secara lokal (API key tidak pernah disimpan).",
                11.5f,
                UiKit.COLOR_TEXT_SECONDARY
            ).apply { setPadding(0, UiKit.dp(ctx, 2), 0, UiKit.dp(ctx, 8)) }
        )

        (aiTaskSearchInput.parent as? ViewGroup)?.removeView(aiTaskSearchInput)
        aiTasksScrollContent.addView(aiTaskSearchInput, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        val filterRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val filters: List<Pair<String, AiTaskStatus?>> = listOf(
            "Semua (${allTasks.size})" to null,
            "Selesai" to AiTaskStatus.COMPLETED,
            "Gagal" to AiTaskStatus.FAILED,
            "Diblokir" to AiTaskStatus.BLOCKED,
            "Berjalan" to AiTaskStatus.IN_PROGRESS,
            "Rencana" to AiTaskStatus.PLANNED
        )
        for ((label, status) in filters) {
            filterRow.addView(
                UiKit.makeChip(ctx, label, aiTaskStatusFilter == status) {
                    aiTaskStatusFilter = status
                    renderAiTasksScreen()
                }
            )
            UiKit.addSpacer(filterRow, ctx, widthDp = 6)
        }
        aiTasksScrollContent.addView(
            HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(filterRow)
            },
            UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx)
        )

        val visible = AiTaskCodec.filterTasks(allTasks, aiTaskStatusFilter, aiTaskSearchInput.text.toString())
        if (visible.isEmpty()) {
            aiTasksScrollContent.addView(
                UiKit.makeEmptyState(
                    ctx,
                    if (allTasks.isEmpty()) "Belum Ada Tugas AI" else "Tidak Ada Tugas Cocok",
                    if (allTasks.isEmpty()) {
                        "Buat rencana perintah di tab AI Agent; seluruh riwayat tugas akan tersimpan otomatis di sini."
                    } else {
                        "Ubah kata kunci pencarian atau filter status."
                    },
                    "Buka AI Agent"
                ) { switchMode(TerminalMode.AI_AGENT) }
            )
            return
        }

        for (task in visible) {
            val card = UiKit.makeCard(ctx, 12)
            val top = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(
                UiKit.makeText(ctx, task.prompt, 13.5f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                    layoutParams = UiKit.lpWeight(1f, horizontal = true)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            UiKit.addSpacer(top, ctx, widthDp = 6)
            val (sBg, sFg) = taskStatusColors(task.status)
            top.addView(UiKit.makeBadge(ctx, task.status.label, sBg, sFg))
            card.addView(top)

            card.addView(
                UiKit.makeText(
                    ctx,
                    "${task.completedStepsCount()}/${task.steps.size} langkah selesai • ${task.provider.label} (${task.model}) • ${task.serverName} • ${dateTimeFmt.format(Date(task.updatedAtMs))}",
                    11f,
                    UiKit.COLOR_TEXT_SECONDARY
                ).apply { setPadding(0, UiKit.dp(ctx, 4), 0, 0) }
            )

            val snippet = when {
                task.haltedReason.isNotBlank() -> task.haltedReason
                task.steps.any { it.outputSummary.isNotBlank() } ->
                    task.steps.lastOrNull { it.outputSummary.isNotBlank() }?.outputSummary.orEmpty()
                else -> task.summary
            }
            if (snippet.isNotBlank()) {
                card.addView(
                    UiKit.makeText(ctx, snippet, 11.5f, UiKit.COLOR_ACCENT, mono = true).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, UiKit.dp(ctx, 4), 0, 0)
                    }
                )
            }
            card.setOnClickListener {
                selectedAiTaskId = task.id
                renderAiTasksScreen()
            }
            aiTasksScrollContent.addView(card, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        }
    }

    private fun renderAiTaskDetail(task: AiCommandPlan) {
        val navRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        navRow.addView(
            UiKit.makeButton(ctx, "← Daftar Tugas", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                selectedAiTaskId = null
                renderAiTasksScreen()
            }
        )
        UiKit.addSpacer(navRow, ctx, widthDp = 8)
        navRow.addView(
            UiKit.makeButton(ctx, "Salin Ringkasan", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = true) {
                UiKit.copyToClipboard(ctx, "AI Task Detail", formatTaskSummaryText(task))
            }
        )
        UiKit.addSpacer(navRow, ctx, widthDp = 8)
        navRow.addView(
            UiKit.makeButton(ctx, "Hapus", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                prefs.deleteAiTask(task.id)
                if (currentPlan?.id == task.id) currentPlan = null
                selectedAiTaskId = null
                rebuildModeSwitch()
                renderAiTasksScreen()
                Toast.makeText(ctx, "Tugas AI dihapus", Toast.LENGTH_SHORT).show()
            }
        )
        aiTasksScrollContent.addView(navRow, UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx))

        // Task metadata card
        val metaCard = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, "Detail Tugas AI", 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
            }
        )
        val (sBg, sFg) = taskStatusColors(task.status)
        top.addView(UiKit.makeBadge(ctx, task.status.label, sBg, sFg))
        metaCard.addView(top)

        metaCard.addView(
            UiKit.makeText(ctx, "Prompt:\n${task.prompt}", 13f, UiKit.COLOR_TEXT_PRIMARY).apply {
                setPadding(0, UiKit.dp(ctx, 8), 0, UiKit.dp(ctx, 6))
            }
        )
        metaCard.addView(
            UiKit.makeText(
                ctx,
                "Server  : ${task.serverName}\n" +
                    "Provider: ${task.provider.label} (${task.model})\n" +
                    "Dibuat  : ${dateTimeFmt.format(Date(task.createdAtMs))}\n" +
                    "Diubah  : ${dateTimeFmt.format(Date(task.updatedAtMs))}\n" +
                    "Progres : ${task.completedStepsCount()}/${task.steps.size} langkah selesai\n" +
                    "API Key : Tidak disimpan di riwayat",
                11.5f,
                UiKit.COLOR_TEXT_SECONDARY,
                mono = true
            )
        )
        if (task.summary.isNotBlank()) {
            metaCard.addView(
                UiKit.makeText(ctx, "Ringkasan: ${task.summary}", 12f, UiKit.COLOR_ACCENT).apply {
                    setPadding(0, UiKit.dp(ctx, 6), 0, 0)
                }
            )
        }
        if (task.haltedReason.isNotBlank()) {
            metaCard.addView(
                UiKit.makeText(ctx, "Alasan Berhenti: ${task.haltedReason}", 12f, 0xFFFCA5A5.toInt(), bold = true).apply {
                    setPadding(0, UiKit.dp(ctx, 6), 0, 0)
                }
            )
        }
        if (task.hasNextExecutableStep() && TierPolicy.isAiAgentAllowed(prefs.getTier())) {
            UiKit.addSpacer(metaCard, ctx, heightDp = 10)
            metaCard.addView(
                UiKit.makeButton(ctx, "Lanjutkan di AI Agent →", UiKit.COLOR_PURPLE_BG, Color.WHITE, small = true) {
                    currentPlan = task
                    selectedAiTaskId = null
                    switchMode(TerminalMode.AI_AGENT)
                }
            )
        }
        aiTasksScrollContent.addView(metaCard, UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx))

        aiTasksScrollContent.addView(
            UiKit.makeText(ctx, "Daftar Langkah (${task.steps.size})", 13f, UiKit.COLOR_TEXT_SECONDARY, bold = true).apply {
                setPadding(0, 0, 0, UiKit.dp(ctx, 6))
            }
        )

        for (step in task.steps) {
            val stepCard = UiKit.makeCard(ctx, 12)
            val sTop = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            sTop.addView(
                UiKit.makeText(ctx, "${step.index}. ${step.title}", 13.5f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                    layoutParams = UiKit.lpWeight(1f, horizontal = true)
                }
            )
            val (stBg, stFg) = stepStatusColors(step.status)
            val stText = if (step.exitCode != null) "${step.status.label} (exit ${step.exitCode})" else step.status.label
            sTop.addView(UiKit.makeBadge(ctx, stText, stBg, stFg))
            stepCard.addView(sTop)

            val riskText = if (step.safety.isBlocked) "DIBLOKIR • ${step.safety.reason}" else "Risiko ${step.safety.riskLevel.label} • ${step.safety.reason}"
            stepCard.addView(
                UiKit.makeText(
                    ctx,
                    riskText,
                    11f,
                    if (step.safety.isBlocked || step.safety.riskLevel == AiRiskLevel.DANGEROUS) 0xFFFCA5A5.toInt()
                    else if (step.safety.riskLevel == AiRiskLevel.CAUTION) UiKit.COLOR_AMBER
                    else UiKit.COLOR_GREEN
                ).apply { setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 4)) }
            )

            stepCard.addView(
                UiKit.makeText(ctx, "$ ${step.command}", 12f, UiKit.COLOR_ACCENT, mono = true).apply {
                    setTextIsSelectable(true)
                    background = UiKit.roundedBg(ctx, UiKit.COLOR_CONSOLE_BG, 6, UiKit.COLOR_BORDER, 1)
                    val p = UiKit.dp(ctx, 8)
                    setPadding(p, p, p, p)
                },
                UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx)
            )

            if (step.explanation.isNotBlank()) {
                stepCard.addView(UiKit.makeText(ctx, step.explanation, 12f, UiKit.COLOR_TEXT_SECONDARY))
            }
            if (step.outputSummary.isNotBlank()) {
                stepCard.addView(
                    UiKit.makeText(ctx, "Output ringkas:\n${step.outputSummary}", 11.5f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
                        setTextIsSelectable(true)
                        background = UiKit.roundedBg(ctx, UiKit.COLOR_CONSOLE_BG, 6)
                        val p = UiKit.dp(ctx, 8)
                        setPadding(p, p, p, p)
                    },
                    UiKit.lpMatchWrap(topDp = 6, ctx = ctx)
                )
            }
            if (step.errorMessage.isNotBlank()) {
                stepCard.addView(
                    UiKit.makeText(ctx, "Catatan/Error: ${step.errorMessage}", 11.5f, 0xFFFCA5A5.toInt()).apply {
                        setPadding(0, UiKit.dp(ctx, 6), 0, 0)
                    }
                )
            }
            UiKit.addSpacer(stepCard, ctx, heightDp = 6)
            stepCard.addView(
                UiKit.makeButton(ctx, "Salin Perintah", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                    UiKit.copyToClipboard(ctx, "AI Step Command", step.command)
                },
                UiKit.lpWrapWrap()
            )
            aiTasksScrollContent.addView(stepCard, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        }
    }

    private fun formatTaskSummaryText(task: AiCommandPlan): String = buildString {
        append("Tugas AI: ").append(task.prompt).append('\n')
        append("Server  : ").append(task.serverName).append('\n')
        append("Provider: ").append(task.provider.label).append(" (").append(task.model).append(")\n")
        append("Status  : ").append(task.status.label).append(" (")
            .append(task.completedStepsCount()).append('/').append(task.steps.size).append(" langkah)\n")
        if (task.haltedReason.isNotBlank()) append("Berhenti: ").append(task.haltedReason).append('\n')
        append('\n')
        for (s in task.steps) {
            append("${s.index}. ${s.title} [${s.status.label}]\n")
            append("   $ ${s.command}\n")
            if (s.outputSummary.isNotBlank()) append("   Output: ${s.outputSummary}\n")
            if (s.errorMessage.isNotBlank()) append("   Error : ${s.errorMessage}\n")
        }
    }

    private fun taskStatusColors(status: AiTaskStatus): Pair<Int, Int> = when (status) {
        AiTaskStatus.COMPLETED -> UiKit.COLOR_GREEN_BG to UiKit.COLOR_GREEN
        AiTaskStatus.FAILED, AiTaskStatus.BLOCKED -> UiKit.COLOR_RED_BG to 0xFFFCA5A5.toInt()
        AiTaskStatus.IN_PROGRESS -> UiKit.COLOR_ACCENT_DARK to Color.WHITE
        AiTaskStatus.PLANNED -> UiKit.COLOR_AMBER_BG to UiKit.COLOR_AMBER
        AiTaskStatus.ABORTED -> UiKit.COLOR_SURFACE_ALT to UiKit.COLOR_TEXT_SECONDARY
    }

    private fun stepStatusColors(status: AiStepStatus): Pair<Int, Int> = when (status) {
        AiStepStatus.SUCCESS -> UiKit.COLOR_GREEN_BG to UiKit.COLOR_GREEN
        AiStepStatus.FAILED, AiStepStatus.BLOCKED -> UiKit.COLOR_RED_BG to 0xFFFCA5A5.toInt()
        AiStepStatus.RUNNING -> UiKit.COLOR_ACCENT_DARK to Color.WHITE
        AiStepStatus.PENDING -> UiKit.COLOR_AMBER_BG to UiKit.COLOR_AMBER
        AiStepStatus.SKIPPED, AiStepStatus.ABORTED -> UiKit.COLOR_SURFACE_ALT to UiKit.COLOR_TEXT_SECONDARY
    }

    private fun renderAiHistory() {
        aiHistoryHost.removeAllViews()
        val entries = prefs.getAiHistory()
        if (entries.isEmpty()) {
            aiHistoryHost.addView(
                UiKit.makeText(ctx, "Belum ada riwayat command AI.", 12f, UiKit.COLOR_TEXT_SECONDARY)
            )
            return
        }
        for (e in entries.take(20)) {
            val card = UiKit.makeCard(ctx, 10)
            val top = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(
                UiKit.makeText(ctx, "$ ${e.command}", 12.5f, UiKit.COLOR_ACCENT, bold = true, mono = true).apply {
                    layoutParams = UiKit.lpWeight(1f, horizontal = true)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            val badgeText = when {
                e.blocked -> "BLOCKED"
                e.executed -> "${e.riskLevel.label} • exit ${e.exitCode ?: "?"}"
                else -> e.riskLevel.label
            }
            val badgeBg = when {
                e.blocked || e.riskLevel == AiRiskLevel.DANGEROUS -> UiKit.COLOR_RED_BG
                e.riskLevel == AiRiskLevel.CAUTION -> UiKit.COLOR_AMBER_BG
                else -> UiKit.COLOR_GREEN_BG
            }
            top.addView(UiKit.makeBadge(ctx, badgeText, badgeBg, Color.WHITE))
            card.addView(top)

            card.addView(
                UiKit.makeText(
                    ctx,
                    "\"${e.prompt}\" • ${e.provider} • ${e.serverName} • ${timeFmt.format(Date(e.timestampMs))}",
                    11f,
                    UiKit.COLOR_TEXT_SECONDARY
                ).apply { setPadding(0, UiKit.dp(ctx, 3), 0, 0) }
            )
            if (e.outputPreview.isNotBlank()) {
                card.addView(
                    UiKit.makeText(ctx, e.outputPreview, 11f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, UiKit.dp(ctx, 3), 0, 0)
                    }
                )
            }
            aiHistoryHost.addView(card, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))
        }
    }

    private fun formatCombinedOutput(stdout: String, stderr: String): String {
        val sb = StringBuilder()
        if (stdout.isNotBlank()) sb.append(stdout.trimEnd())
        if (stderr.isNotBlank()) {
            if (sb.isNotEmpty()) sb.append("\n--- stderr ---\n")
            sb.append(stderr.trimEnd())
        }
        return if (sb.isEmpty()) "(perintah selesai tanpa output)" else sb.toString()
    }

    private fun showHistoryDetailDialog(item: TerminalHistoryEntry) {
        val bodyText = buildString {
            append("Server: ").append(item.serverName).append('\n')
            append("Waktu: ").append(timeFmt.format(Date(item.timestampMs))).append('\n')
            append("Perintah: $ ").append(item.command).append('\n')
            if (item.error != null) {
                append("Error: ").append(item.error.title).append('\n')
                append("Penyebab: ").append(item.error.cause).append('\n')
                if (item.error.detail.isNotBlank()) append("Detail: ").append(item.error.detail)
            } else {
                append("Exit code: ").append(item.exitCode).append("\n\n")
                append(formatCombinedOutput(item.stdout, item.stderr))
            }
        }
        val tv = UiKit.makeText(ctx, bodyText, 12f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
            setTextIsSelectable(true)
            val p = UiKit.dp(ctx, 14)
            setPadding(p, p, p, p)
        }
        AlertDialog.Builder(ctx)
            .setTitle("Detail Eksekusi")
            .setView(ScrollView(ctx).apply {
                setBackgroundColor(UiKit.COLOR_CONSOLE_BG)
                addView(tv)
            })
            .setNeutralButton("Salin") { _, _ -> UiKit.copyToClipboard(ctx, "SSHKU Output", bodyText) }
            .setPositiveButton("Jalankan Ulang") { _, _ ->
                commandInput.setText(item.command)
                executeShellCommand(item.command)
            }
            .setNegativeButton("Tutup", null)
            .show()
    }
}
