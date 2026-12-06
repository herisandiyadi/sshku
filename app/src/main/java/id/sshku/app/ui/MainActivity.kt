package id.sshku.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import id.sshku.app.data.AppPreferences
import id.sshku.app.data.BackupManager
import id.sshku.app.model.HostKeyMismatch
import id.sshku.app.model.Tier
import id.sshku.app.service.AiAgentService
import id.sshku.app.service.DockerService
import id.sshku.app.service.SftpService
import id.sshku.app.service.SftpTransferManager
import id.sshku.app.ssh.SshClientManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

enum class MainTab(val label: String) {
    SERVERS("Server"),
    TERMINAL("Terminal"),
    DOCKER("Docker"),
    SFTP("SFTP"),
    SETTINGS("Pengaturan")
}

class MainActivity : Activity() {

    private lateinit var prefs: AppPreferences
    private lateinit var sshManager: SshClientManager
    private lateinit var dockerService: DockerService
    private lateinit var sftpService: SftpService
    private lateinit var transferManager: SftpTransferManager
    private lateinit var aiService: AiAgentService
    private lateinit var executor: ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var serverPillBtn: TextView
    private lateinit var tierPillBadge: TextView
    private lateinit var contentFrame: FrameLayout
    private val tabButtons = LinkedHashMap<MainTab, TextView>()

    private lateinit var serverTab: ServerTabView
    private lateinit var terminalTab: TerminalTabView
    private lateinit var dockerTab: DockerTabView
    private lateinit var sftpTab: SftpTabView
    private lateinit var settingsTab: SettingsTabView
    private lateinit var pinOverlay: PinLockOverlay

    private var activeTab: MainTab = MainTab.SERVERS
    private var pendingExportIncludeSecrets = false
    private var suppressNextLockForPicker = false
    private var wasBackgrounded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        prefs = AppPreferences(this)
        sshManager = SshClientManager(prefs)
        dockerService = DockerService(sshManager)
        sftpService = SftpService(sshManager)
        transferManager = SftpTransferManager(prefs, sftpService, mainHandler)
        aiService = AiAgentService(sshManager)
        executor = Executors.newCachedThreadPool()

        val outerFrame = FrameLayout(this).apply {
            setBackgroundColor(UiKit.COLOR_BG)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.COLOR_BG)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top app bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.COLOR_BAR)
            setPadding(
                UiKit.dp(this@MainActivity, 12),
                UiKit.dp(this@MainActivity, 10),
                UiKit.dp(this@MainActivity, 12),
                UiKit.dp(this@MainActivity, 10)
            )
        }
        topBar.addView(
            UiKit.makeText(this, "SSHKU", 18f, UiKit.COLOR_ACCENT, bold = true).apply {
                setPadding(0, 0, UiKit.dp(this@MainActivity, 10), 0)
            }
        )

        serverPillBtn = UiKit.makeText(this, "Pilih Server", 12f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
            background = UiKit.roundedBg(this@MainActivity, UiKit.COLOR_SURFACE, 18, UiKit.COLOR_BORDER, 1)
            setPadding(
                UiKit.dp(this@MainActivity, 10),
                UiKit.dp(this@MainActivity, 5),
                UiKit.dp(this@MainActivity, 10),
                UiKit.dp(this@MainActivity, 5)
            )
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = UiKit.lpWeight(1f, horizontal = true)
            setOnClickListener { showQuickServerPicker() }
        }
        topBar.addView(serverPillBtn)
        UiKit.addSpacer(topBar, this, widthDp = 8)

        tierPillBadge = UiKit.makeBadge(this, "Free", UiKit.COLOR_AMBER_BG, UiKit.COLOR_AMBER).apply {
            setOnClickListener { openPaywall(Tier.PREMIUM) }
        }
        topBar.addView(tierPillBadge)
        root.addView(topBar, UiKit.lpMatchWrap())

        root.addView(View(this).apply {
            setBackgroundColor(UiKit.COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@MainActivity, 1))
        })

        contentFrame = FrameLayout(this)
        root.addView(contentFrame, UiKit.lpWeight(1f))

        root.addView(View(this).apply {
            setBackgroundColor(UiKit.COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@MainActivity, 1))
        })

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(UiKit.COLOR_BAR)
            setPadding(
                UiKit.dp(this@MainActivity, 4),
                UiKit.dp(this@MainActivity, 6),
                UiKit.dp(this@MainActivity, 4),
                UiKit.dp(this@MainActivity, 6)
            )
        }
        for (tab in MainTab.values()) {
            val btn = UiKit.makeText(this, tab.label, 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(
                    UiKit.dp(this@MainActivity, 4),
                    UiKit.dp(this@MainActivity, 8),
                    UiKit.dp(this@MainActivity, 4),
                    UiKit.dp(this@MainActivity, 8)
                )
                setOnClickListener { switchTab(tab) }
            }
            tabButtons[tab] = btn
            bottomBar.addView(btn, UiKit.lpWeight(1f, horizontal = true))
        }
        root.addView(bottomBar, UiKit.lpMatchWrap())

        // Instantiate tab views
        serverTab = ServerTabView(
            ctx = this,
            prefs = prefs,
            onServersChanged = {
                updateTopBar()
                terminalTab.refreshHeader()
                settingsTab.refresh()
            },
            onOpenTabForServer = { _, targetTab, openAi ->
                updateTopBar()
                switchTab(targetTab, forceReload = true)
                if (targetTab == MainTab.TERMINAL) {
                    terminalTab.switchMode(if (openAi) TerminalMode.AI_AGENT else TerminalMode.SHELL)
                }
            },
            onRequestPickPemKey = { launchPemKeyPicker() }
        )
        terminalTab = TerminalTabView(
            ctx = this,
            prefs = prefs,
            ssh = sshManager,
            aiService = aiService,
            executor = executor,
            mainHandler = mainHandler,
            onNavigateToServers = { switchTab(MainTab.SERVERS) },
            onNavigateToSettings = { switchTab(MainTab.SETTINGS) },
            onOpenPaywall = { highlight -> openPaywall(highlight) },
            onTrustHostKey = { mismatch, onAccepted -> confirmTrustChangedHostKey(mismatch, onAccepted) }
        )
        dockerTab = DockerTabView(
            ctx = this,
            prefs = prefs,
            dockerService = dockerService,
            executor = executor,
            mainHandler = mainHandler,
            onNavigateToServers = { switchTab(MainTab.SERVERS) },
            onOpenPaywall = { highlight -> openPaywall(highlight) },
            onTrustHostKey = { mismatch, onAccepted -> confirmTrustChangedHostKey(mismatch, onAccepted) }
        )
        sftpTab = SftpTabView(
            ctx = this,
            prefs = prefs,
            sftpService = sftpService,
            transferManager = transferManager,
            executor = executor,
            mainHandler = mainHandler,
            onNavigateToServers = { switchTab(MainTab.SERVERS) },
            onOpenPaywall = { highlight -> openPaywall(highlight) },
            onServerSwitched = {
                updateTopBar()
                serverTab.refresh()
                terminalTab.refreshHeader()
            },
            onRequestFilePicker = { launchSystemFilePicker() },
            onTrustHostKey = { mismatch, onAccepted -> confirmTrustChangedHostKey(mismatch, onAccepted) }
        )
        settingsTab = SettingsTabView(
            ctx = this,
            prefs = prefs,
            aiService = aiService,
            executor = executor,
            mainHandler = mainHandler,
            onTierChanged = { handleTierUpdated() },
            onOpenPaywall = { highlight -> openPaywall(highlight) },
            onRequestExportBackup = { includeSecrets -> launchBackupExportPicker(includeSecrets) },
            onRequestImportBackup = { launchBackupImportPicker() }
        )

        contentFrame.addView(serverTab.root)
        contentFrame.addView(terminalTab.root)
        contentFrame.addView(dockerTab.root)
        contentFrame.addView(sftpTab.root)
        contentFrame.addView(settingsTab.root)

        pinOverlay = PinLockOverlay(this, prefs) {
            if (activeTab == MainTab.DOCKER) {
                dockerTab.setAppInForeground(true)
            }
        }

        outerFrame.addView(root)
        outerFrame.addView(
            pinOverlay.root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(outerFrame)
        updateTopBar()
        switchTab(MainTab.SERVERS)

        if (prefs.isPinEnabled()) {
            pinOverlay.showLock()
        }
    }

    override fun onResume() {
        super.onResume()
        if (wasBackgrounded && prefs.isPinEnabled() && !suppressNextLockForPicker) {
            pinOverlay.showLock()
        }
        wasBackgrounded = false
        suppressNextLockForPicker = false
        dockerTab.setAppInForeground(!pinOverlay.isVisible())
    }

    override fun onPause() {
        super.onPause()
        // Immediately stop Docker Stats polling when leaving foreground
        dockerTab.setAppInForeground(false)
    }

    override fun onStop() {
        super.onStop()
        dockerTab.setAppInForeground(false)
        if (!suppressNextLockForPicker) {
            wasBackgrounded = true
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        dockerTab.setAppInForeground(false)
        aiService.abortAll()
        transferManager.shutdown()
        executor.shutdownNow()
    }

    private fun openPaywall(highlightTier: Tier) {
        PaywallDialog.show(this, prefs, highlightTier) {
            handleTierUpdated()
        }
    }

    private fun handleTierUpdated() {
        updateTopBar()
        settingsTab.refresh()
        terminalTab.refreshHeader()
        when (activeTab) {
            MainTab.DOCKER -> dockerTab.onTabVisible(forceReload = false)
            MainTab.SFTP -> sftpTab.onTabVisible(forceReload = false)
            else -> {}
        }
    }

    private fun confirmTrustChangedHostKey(mismatch: HostKeyMismatch, onAccepted: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Perbarui Host Key Fingerprint?")
            .setMessage(
                "PERINGATAN KEAMANAN:\nFingerprint SSH untuk ${mismatch.hostPort} telah BERUBAH!\n\n" +
                    "Fingerprint lama:\n${mismatch.expectedFingerprint}\n\n" +
                    "Fingerprint baru (${mismatch.keyType}):\n${mismatch.actualFingerprint}\n\n" +
                    "Hanya lanjutkan jika Anda yakin server baru saja di-reinstall atau host key diganti secara sah."
            )
            .setNegativeButton("Batal (Tetap Blokir)", null)
            .setPositiveButton("Saya Percaya, Perbarui") { _, _ ->
                sshManager.trustChangedHostKey(mismatch)
                settingsTab.refresh()
                Toast.makeText(this, "Host key ${mismatch.hostPort} diperbarui", Toast.LENGTH_SHORT).show()
                onAccepted()
            }
            .show()
    }

    private fun updateTopBar() {
        val server = prefs.getSelectedServer()
        serverPillBtn.text = if (server == null) {
            "Belum ada server"
        } else {
            val idx = prefs.getServerIndex(server.id) + 1
            "#$idx ${server.name} ▾"
        }

        val tier = prefs.getTier()
        tierPillBadge.text = tier.label
        when (tier) {
            Tier.FREE -> {
                tierPillBadge.background = UiKit.roundedBg(this, UiKit.COLOR_AMBER_BG, 20)
                tierPillBadge.setTextColor(UiKit.COLOR_AMBER)
            }
            Tier.PRO -> {
                tierPillBadge.background = UiKit.roundedBg(this, UiKit.COLOR_ACCENT_DARK, 20)
                tierPillBadge.setTextColor(Color.WHITE)
            }
            Tier.PREMIUM -> {
                tierPillBadge.background = UiKit.roundedBg(this, UiKit.COLOR_PURPLE_BG, 20)
                tierPillBadge.setTextColor(UiKit.COLOR_PURPLE)
            }
        }
    }

    private fun switchTab(tab: MainTab, forceReload: Boolean = false) {
        if (activeTab == MainTab.DOCKER && tab != MainTab.DOCKER) {
            dockerTab.onTabHidden()
        }
        activeTab = tab
        serverTab.root.visibility = if (tab == MainTab.SERVERS) View.VISIBLE else View.GONE
        terminalTab.root.visibility = if (tab == MainTab.TERMINAL) View.VISIBLE else View.GONE
        dockerTab.root.visibility = if (tab == MainTab.DOCKER) View.VISIBLE else View.GONE
        sftpTab.root.visibility = if (tab == MainTab.SFTP) View.VISIBLE else View.GONE
        settingsTab.root.visibility = if (tab == MainTab.SETTINGS) View.VISIBLE else View.GONE

        for ((t, btn) in tabButtons) {
            if (t == tab) {
                btn.background = UiKit.roundedBg(this, UiKit.COLOR_SURFACE, 8)
                btn.setTextColor(UiKit.COLOR_ACCENT)
            } else {
                btn.background = null
                btn.setTextColor(UiKit.COLOR_TEXT_SECONDARY)
            }
        }

        when (tab) {
            MainTab.SERVERS -> serverTab.refresh()
            MainTab.TERMINAL -> terminalTab.refreshHeader()
            MainTab.DOCKER -> dockerTab.onTabVisible(forceReload)
            MainTab.SFTP -> sftpTab.onTabVisible(forceReload)
            MainTab.SETTINGS -> settingsTab.refresh()
        }
    }

    private fun showQuickServerPicker() {
        val servers = prefs.getServers()
        if (servers.isEmpty()) {
            switchTab(MainTab.SERVERS)
            serverTab.showServerFormDialog(null)
            return
        }
        val labels = servers.mapIndexed { idx, s ->
            "#${idx + 1} [${s.normalizedGroup()}] ${s.name} (${s.displayEndpoint()})"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Pilih Server Aktif")
            .setItems(labels) { _, which ->
                val chosen = servers[which]
                prefs.setSelectedServerId(chosen.id)
                updateTopBar()
                serverTab.refresh()
                terminalTab.refreshHeader()
                when (activeTab) {
                    MainTab.DOCKER -> dockerTab.onTabVisible(forceReload = true)
                    MainTab.SFTP -> sftpTab.onTabVisible(forceReload = true)
                    else -> {}
                }
            }
            .setNeutralButton("+ Tambah Server") { _, _ ->
                switchTab(MainTab.SERVERS)
                serverTab.showServerFormDialog(null)
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // ==================== SYSTEM DOCUMENT PICKERS ====================

    private fun launchSystemFilePicker() {
        suppressNextLockForPicker = true
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK_UPLOAD_FILE)
    }

    private fun launchPemKeyPicker() {
        suppressNextLockForPicker = true
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK_PEM_KEY)
    }

    private fun launchBackupExportPicker(includeSecrets: Boolean) {
        pendingExportIncludeSecrets = includeSecrets
        suppressNextLockForPicker = true
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "sshku-backup-$stamp.json")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_EXPORT_BACKUP)
    }

    private fun launchBackupImportPicker() {
        suppressNextLockForPicker = true
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_IMPORT_BACKUP)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_PICK_UPLOAD_FILE -> sftpTab.handlePickedUploadUri(uri)
            REQ_PICK_PEM_KEY -> serverTab.handlePickedPemKeyUri(uri)
            REQ_EXPORT_BACKUP -> writeBackupJsonToUri(uri, pendingExportIncludeSecrets)
            REQ_IMPORT_BACKUP -> readAndConfirmBackupImport(uri)
        }
    }

    private fun writeBackupJsonToUri(uri: Uri, includeSecrets: Boolean) {
        try {
            val json = BackupManager.exportToJson(
                servers = prefs.getServers(),
                quickCommands = prefs.getQuickCommands(),
                bookmarksByServerId = prefs.getAllBookmarks(),
                includeSecrets = includeSecrets
            )
            contentResolver.openOutputStream(uri)?.use { os ->
                OutputStreamWriter(os, StandardCharsets.UTF_8).use { writer ->
                    writer.write(json)
                    writer.flush()
                }
            }
            Toast.makeText(
                this,
                "Backup JSON berhasil disimpan (${prefs.getServers().size} server)",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Gagal menyimpan backup JSON: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun readAndConfirmBackupImport(uri: Uri) {
        try {
            val raw = contentResolver.openInputStream(uri)?.use { stream ->
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).readText()
            } ?: ""
            val bundle = BackupManager.parseFromJson(raw)
            val totalBookmarks = bundle.bookmarksByServerId.values.sumOf { it.size }
            val secretNote = if (bundle.includesSecrets) "Menyertakan kredensial server" else "Tanpa kredensial (aman)"

            AlertDialog.Builder(this)
                .setTitle("Konfirmasi Restore Backup JSON")
                .setMessage(
                    "Ditemukan:\n" +
                        "• ${bundle.servers.size} server\n" +
                        "• ${bundle.quickCommands.size} quick commands\n" +
                        "• $totalBookmarks bookmark SFTP\n" +
                        "• $secretNote\n\n" +
                        "Pilih mode pemulihan:"
                )
                .setNegativeButton("Batal", null)
                .setNeutralButton("Gabungkan (Merge)") { _, _ ->
                    prefs.applyBackup(bundle, replaceExisting = false)
                    onBackupApplied("Backup digabungkan")
                }
                .setPositiveButton("Timpa Semua (Replace)") { _, _ ->
                    prefs.applyBackup(bundle, replaceExisting = true)
                    onBackupApplied("Backup diterapkan (menimpa data lama)")
                }
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, "Berkas backup tidak valid: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun onBackupApplied(msg: String) {
        updateTopBar()
        serverTab.refresh()
        terminalTab.refreshHeader()
        settingsTab.refresh()
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQ_PICK_UPLOAD_FILE = 4101
        private const val REQ_PICK_PEM_KEY = 4102
        private const val REQ_EXPORT_BACKUP = 4103
        private const val REQ_IMPORT_BACKUP = 4104
    }
}
