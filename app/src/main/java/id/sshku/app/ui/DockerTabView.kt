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
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import id.sshku.app.data.AppPreferences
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
import id.sshku.app.model.DockerNetworkCreateSpec
import id.sshku.app.model.DockerProbeResult
import id.sshku.app.model.DockerVolume
import id.sshku.app.model.HostKeyMismatch
import id.sshku.app.model.SshResult
import id.sshku.app.model.Tier
import id.sshku.app.service.DockerService
import id.sshku.app.tier.FeatureGate
import id.sshku.app.tier.TierPolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService

enum class DockerSubTab(val label: String, val gate: FeatureGate) {
    CONTAINERS("Containers", FeatureGate.DOCKER_CONTAINERS),
    IMAGES("Images [Pro]", FeatureGate.DOCKER_IMAGES),
    VOLUMES("Volumes [Pro]", FeatureGate.DOCKER_VOLUMES),
    NETWORKS("Networks [Pro]", FeatureGate.DOCKER_NETWORKS),
    STATS("Stats [Prem]", FeatureGate.DOCKER_STATS),
    COMPOSE("Compose [Prem]", FeatureGate.DOCKER_COMPOSE),
    FORMULAS("Formulas [Prem]", FeatureGate.DOCKER_FORMULAS)
}

class DockerTabView(
    private val ctx: Context,
    private val prefs: AppPreferences,
    private val dockerService: DockerService,
    private val executor: ExecutorService,
    private val mainHandler: Handler,
    private val onNavigateToServers: () -> Unit,
    private val onOpenPaywall: (Tier) -> Unit,
    private val onTrustHostKey: (HostKeyMismatch, () -> Unit) -> Unit
) {
    val root: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 8))
    }

    private val subtitle = UiKit.makeText(ctx, "", 12f, UiKit.COLOR_TEXT_SECONDARY, mono = true)
    private val routeBar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = UiKit.roundedBg(ctx, UiKit.COLOR_SURFACE, 10, UiKit.COLOR_BORDER, 1)
        val p = UiKit.dp(ctx, 8)
        setPadding(p, UiKit.dp(ctx, 6), p, UiKit.dp(ctx, 6))
        visibility = View.GONE
    }
    private val routeBadgeView = UiKit.makeBadge(ctx, "Probe: Memeriksa…", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_SECONDARY)
    private val routeDetailText = UiKit.makeText(ctx, "", 11f, UiKit.COLOR_TEXT_SECONDARY, mono = true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val subTabRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val subTabScroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(subTabRow)
    }
    private val subToolbar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val cacheBanner = UiKit.makeText(ctx, "", 11.5f, UiKit.COLOR_AMBER, mono = true).apply {
        visibility = View.GONE
        setPadding(0, 0, 0, UiKit.dp(ctx, 6))
    }
    private val searchInput = UiKit.makeInput(ctx, "Filter nama atau image container…")
    private val stateHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val listView = ListView(ctx).apply {
        divider = null
        dividerHeight = UiKit.dp(ctx, 10)
        isFastScrollEnabled = true
    }

    private var activeSubTab: DockerSubTab = DockerSubTab.CONTAINERS
    private var tabVisible: Boolean = false
    private var appInForeground: Boolean = true

    private var allContainers: List<DockerContainer> = emptyList()
    private var filteredContainers: List<DockerContainer> = emptyList()
    private var images: List<DockerImage> = emptyList()
    private var volumes: List<DockerVolume> = emptyList()
    private var allNetworks: List<DockerNetwork> = emptyList()
    private var filteredNetworks: List<DockerNetwork> = emptyList()
    private var stats: List<DockerContainerStat> = emptyList()
    private var composeProjects: List<DockerComposeProject> = emptyList()
    private val formulas: List<DockerFormula> = DockerService.builtInFormulas()

    private var activeProbe: DockerProbeResult? = null
    private var probing: Boolean = false
    private var loadedServerId: String? = null
    private var busy = false

    // Live Stats Polling state (Premium) — strictly paused when backgrounded or off-tab
    private var statsPollingEnabled = true
    private var statsPollInFlight = false
    private val statsPollRunnable = Runnable { pollStatsOnce() }
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = when (activeSubTab) {
            DockerSubTab.CONTAINERS -> filteredContainers.size
            DockerSubTab.IMAGES -> images.size
            DockerSubTab.VOLUMES -> volumes.size
            DockerSubTab.NETWORKS -> filteredNetworks.size
            DockerSubTab.STATS -> stats.size
            DockerSubTab.COMPOSE -> composeProjects.size
            DockerSubTab.FORMULAS -> formulas.size
        }

        override fun getItem(position: Int): Any = when (activeSubTab) {
            DockerSubTab.CONTAINERS -> filteredContainers[position]
            DockerSubTab.IMAGES -> images[position]
            DockerSubTab.VOLUMES -> volumes[position]
            DockerSubTab.NETWORKS -> filteredNetworks[position]
            DockerSubTab.STATS -> stats[position]
            DockerSubTab.COMPOSE -> composeProjects[position]
            DockerSubTab.FORMULAS -> formulas[position]
        }

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            return when (activeSubTab) {
                DockerSubTab.CONTAINERS -> renderContainerCard(filteredContainers[position])
                DockerSubTab.IMAGES -> renderImageCard(images[position])
                DockerSubTab.VOLUMES -> renderVolumeCard(volumes[position])
                DockerSubTab.NETWORKS -> renderNetworkCard(filteredNetworks[position])
                DockerSubTab.STATS -> renderStatCard(stats[position])
                DockerSubTab.COMPOSE -> renderComposeCard(composeProjects[position])
                DockerSubTab.FORMULAS -> renderFormulaCard(formulas[position])
            }
        }
    }

    init {
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(ctx, 8))
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = UiKit.lpWeight(1f, horizontal = true)
            addView(UiKit.makeText(ctx, "Docker Manager", 17f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
            addView(subtitle)
        }
        header.addView(titleCol)
        header.addView(
            UiKit.makeButton(ctx, "+ Wizard", UiKit.COLOR_PURPLE_BG, Color.WHITE, small = true) {
                if (TierPolicy.isFeatureAllowed(prefs.getTier(), FeatureGate.DOCKER_WIZARD)) {
                    openCreationWizardDialog(null)
                } else {
                    onOpenPaywall(Tier.PREMIUM)
                }
            }
        )
        UiKit.addSpacer(header, ctx, widthDp = 6)
        header.addView(
            UiKit.makeButton(ctx, "Muat Ulang", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = true) {
                refreshActiveSubTab(force = true)
            }
        )
        root.addView(header)

        // Active Docker route & connection probe badge bar
        val routeTextCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = UiKit.lpWeight(1f, horizontal = true)
            addView(routeBadgeView, UiKit.lpWrapWrap())
            addView(routeDetailText.apply { setPadding(0, UiKit.dp(ctx, 3), 0, 0) })
        }
        routeBar.addView(routeTextCol)
        UiKit.addSpacer(routeBar, ctx, widthDp = 6)
        routeBar.addView(
            UiKit.makeButton(ctx, "Probe", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
                runConnectionProbe(forceRefresh = true)
            }
        )
        routeBar.setOnClickListener { showProbeDetailDialog() }
        root.addView(routeBar, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        root.addView(subTabScroll, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        root.addView(subToolbar, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))
        root.addView(cacheBanner, UiKit.lpMatchWrap())

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                when (activeSubTab) {
                    DockerSubTab.CONTAINERS -> applyContainerFilter()
                    DockerSubTab.NETWORKS -> applyNetworkFilter()
                    else -> {}
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        root.addView(searchInput, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        root.addView(stateHost, UiKit.lpMatchWrap())

        listView.adapter = adapter
        root.addView(listView, UiKit.lpWeight(1f))
        rebuildSubTabChips()
    }

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground = inForeground
        if (!inForeground) {
            stopStatsPolling()
        } else if (tabVisible && activeSubTab == DockerSubTab.STATS && statsPollingEnabled) {
            startStatsPollingIfEligible()
        }
    }

    fun onTabHidden() {
        tabVisible = false
        stopStatsPolling()
    }

    fun onTabVisible(forceReload: Boolean = false) {
        tabVisible = true
        val server = prefs.getSelectedServer()
        if (server == null) {
            stopStatsPolling()
            subtitle.text = "Belum ada server aktif"
            routeBar.visibility = View.GONE
            subTabScroll.visibility = View.GONE
            subToolbar.visibility = View.GONE
            searchInput.visibility = View.GONE
            cacheBanner.visibility = View.GONE
            listView.visibility = View.GONE
            stateHost.removeAllViews()
            stateHost.addView(
                UiKit.makeEmptyState(
                    ctx,
                    "Belum Ada Server",
                    "Tambahkan server SSH terlebih dahulu untuk mengelola Docker.",
                    "Buka Daftar Server"
                ) { onNavigateToServers() }
            )
            return
        }

        subtitle.text = "${server.name} (${server.displayEndpoint()})"
        routeBar.visibility = View.VISIBLE
        subTabScroll.visibility = View.VISIBLE
        rebuildSubTabChips()

        val serverChanged = loadedServerId != server.id
        if (serverChanged) {
            loadedServerId = server.id
            allContainers = emptyList()
            filteredContainers = emptyList()
            images = emptyList()
            volumes = emptyList()
            allNetworks = emptyList()
            filteredNetworks = emptyList()
            stats = emptyList()
            composeProjects = emptyList()
            activeProbe = dockerService.getCachedProbe(server.id)
        }
        renderRouteBadge()
        if (activeProbe == null || serverChanged || forceReload) {
            runConnectionProbe(forceRefresh = forceReload || activeProbe == null)
        }

        selectSubTab(activeSubTab, forceReload = forceReload || serverChanged)
    }

    private fun rebuildSubTabChips() {
        subTabRow.removeAllViews()
        val tier = prefs.getTier()
        for (tab in DockerSubTab.values()) {
            val unlocked = TierPolicy.isFeatureAllowed(tier, tab.gate)
            val label = when (tab) {
                DockerSubTab.CONTAINERS -> "Containers"
                DockerSubTab.IMAGES -> if (unlocked) "Images" else "Images (Pro)"
                DockerSubTab.VOLUMES -> if (unlocked) "Volumes" else "Volumes (Pro)"
                DockerSubTab.NETWORKS -> if (unlocked) "Networks" else "Networks (Pro)"
                DockerSubTab.STATS -> if (unlocked) "Stats" else "Stats (Prem)"
                DockerSubTab.COMPOSE -> if (unlocked) "Compose" else "Compose (Prem)"
                DockerSubTab.FORMULAS -> if (unlocked) "Formulas" else "Formulas (Prem)"
            }
            subTabRow.addView(
                UiKit.makeChip(ctx, label, tab == activeSubTab) {
                    selectSubTab(tab, forceReload = true)
                }
            )
            UiKit.addSpacer(subTabRow, ctx, widthDp = 6)
        }
    }

    private fun selectSubTab(tab: DockerSubTab, forceReload: Boolean) {
        if (activeSubTab != tab) {
            stopStatsPolling()
        }
        activeSubTab = tab
        rebuildSubTabChips()
        stateHost.removeAllViews()
        subToolbar.removeAllViews()
        cacheBanner.visibility = View.GONE

        val tier = prefs.getTier()
        if (!TierPolicy.isFeatureAllowed(tier, tab.gate)) {
            stopStatsPolling()
            searchInput.visibility = View.GONE
            subToolbar.visibility = View.GONE
            listView.visibility = View.GONE
            stateHost.addView(UiKit.makeTierLockCard(ctx, tab.gate, tier, onOpenPaywall))
            return
        }

        searchInput.visibility = if (tab == DockerSubTab.CONTAINERS || tab == DockerSubTab.NETWORKS) {
            View.VISIBLE
        } else {
            View.GONE
        }
        searchInput.hint = if (tab == DockerSubTab.NETWORKS) {
            "Filter nama, driver, atau scope network…"
        } else {
            "Filter nama atau image container…"
        }
        rebuildSubToolbar()

        when (tab) {
            DockerSubTab.CONTAINERS -> {
                if (forceReload || allContainers.isEmpty()) loadContainers(force = true)
                else {
                    applyContainerFilter()
                    listView.visibility = if (filteredContainers.isEmpty()) View.GONE else View.VISIBLE
                }
            }
            DockerSubTab.IMAGES -> loadImages()
            DockerSubTab.VOLUMES -> loadVolumes()
            DockerSubTab.NETWORKS -> loadNetworks()
            DockerSubTab.STATS -> {
                adapter.notifyDataSetChanged()
                startStatsPollingIfEligible(immediate = true)
            }
            DockerSubTab.COMPOSE -> loadComposeProjects()
            DockerSubTab.FORMULAS -> {
                listView.visibility = View.VISIBLE
                adapter.notifyDataSetChanged()
            }
        }
    }

    private fun rebuildSubToolbar() {
        subToolbar.removeAllViews()
        when (activeSubTab) {
            DockerSubTab.IMAGES -> {
                subToolbar.visibility = View.VISIBLE
                subToolbar.addView(
                    UiKit.makeButton(ctx, "+ Pull Image", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                        showPullImageDialog()
                    }
                )
            }
            DockerSubTab.NETWORKS -> {
                subToolbar.visibility = View.VISIBLE
                subToolbar.addView(
                    UiKit.makeButton(ctx, "+ Buat Network", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                        showCreateNetworkDialog()
                    }
                )
                UiKit.addSpacer(subToolbar, ctx, widthDp = 8)
                subToolbar.addView(
                    UiKit.makeText(
                        ctx,
                        "Inspect, create, remove, connect/disconnect container",
                        11f,
                        UiKit.COLOR_TEXT_SECONDARY
                    )
                )
            }
            DockerSubTab.STATS -> {
                subToolbar.visibility = View.VISIBLE
                val statusLabel = if (statsPollingEnabled) {
                    "Polling tiap 3.5d (jeda otomatis saat di latar)"
                } else {
                    "Polling dijeda"
                }
                subToolbar.addView(
                    UiKit.makeText(ctx, statusLabel, 11.5f, UiKit.COLOR_GREEN, mono = true).apply {
                        layoutParams = UiKit.lpWeight(1f, horizontal = true)
                    }
                )
                subToolbar.addView(
                    UiKit.makeButton(
                        ctx,
                        if (statsPollingEnabled) "Jeda" else "Lanjut",
                        UiKit.COLOR_SURFACE_ALT,
                        UiKit.COLOR_TEXT_PRIMARY,
                        small = true
                    ) {
                        statsPollingEnabled = !statsPollingEnabled
                        if (statsPollingEnabled) startStatsPollingIfEligible(immediate = true)
                        else stopStatsPolling()
                        rebuildSubToolbar()
                    }
                )
            }
            DockerSubTab.FORMULAS -> {
                subToolbar.visibility = View.VISIBLE
                subToolbar.addView(
                    UiKit.makeText(
                        ctx,
                        "Layanan siap pakai 1-ketuk (konfirmasi sebelum deploy)",
                        11.5f,
                        UiKit.COLOR_TEXT_SECONDARY
                    )
                )
            }
            else -> {
                subToolbar.visibility = View.GONE
            }
        }
    }

    private fun refreshActiveSubTab(force: Boolean) {
        selectSubTab(activeSubTab, forceReload = force)
    }

    // ==================== CONTAINERS + CACHING ====================

    fun loadContainers(force: Boolean = false) {
        val server = prefs.getSelectedServer() ?: return
        if (busy && !force) return
        busy = true
        loadedServerId = server.id
        stateHost.removeAllViews()

        // Show cached containers immediately if available for fast UX
        val cached = prefs.getDockerCache(server.id)
        if (cached != null && cached.containers.isNotEmpty()) {
            allContainers = cached.containers
            applyContainerFilter()
            listView.visibility = View.VISIBLE
            cacheBanner.visibility = View.VISIBLE
            cacheBanner.text = "Menampilkan cache (${timeFmt.format(Date(cached.savedAtMs))}) — menyegarkan dari server…"
        } else {
            listView.visibility = View.GONE
            cacheBanner.visibility = View.GONE
            stateHost.addView(UiKit.makeLoadingView(ctx, "Mengambil daftar container dari ${server.name}…"))
        }

        executor.execute {
            val result = dockerService.listContainers(server)
            mainHandler.post {
                busy = false
                if (activeSubTab != DockerSubTab.CONTAINERS) return@post
                stateHost.removeAllViews()
                when (result) {
                    is DockerListResult.DockerNotFound -> {
                        cacheBanner.visibility = View.GONE
                        allContainers = emptyList()
                        filteredContainers = emptyList()
                        adapter.notifyDataSetChanged()
                        listView.visibility = View.GONE
                        stateHost.addView(
                            UiKit.makeEmptyState(
                                ctx,
                                "Docker Tidak Ditemukan",
                                "${result.message}\n\nPastikan Docker Engine sudah terpasang dan tersedia di PATH.\nDetail: ${result.detail}",
                                "Coba Lagi"
                            ) { loadContainers(force = true) }
                        )
                    }
                    is DockerListResult.Error -> {
                        val stale = prefs.getDockerCache(server.id)
                        if (stale != null && stale.containers.isNotEmpty()) {
                            allContainers = stale.containers
                            applyContainerFilter()
                            listView.visibility = View.VISIBLE
                            cacheBanner.visibility = View.VISIBLE
                            cacheBanner.text = "Offline/Error — menampilkan cache ${timeFmt.format(Date(stale.savedAtMs))} (${stale.containers.size} container)"
                        } else {
                            cacheBanner.visibility = View.GONE
                            listView.visibility = View.GONE
                        }
                        stateHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                result.error,
                                onRetry = { loadContainers(force = true) },
                                onTrustHostKey = { mismatch ->
                                    onTrustHostKey(mismatch) { loadContainers(force = true) }
                                }
                            )
                        )
                    }
                    is DockerListResult.Containers -> {
                        prefs.saveDockerCache(server.id, result.items)
                        cacheBanner.visibility = View.GONE
                        allContainers = result.items
                        applyContainerFilter()
                        if (allContainers.isEmpty()) {
                            listView.visibility = View.GONE
                            stateHost.addView(
                                UiKit.makeEmptyState(
                                    ctx,
                                    "Belum Ada Container",
                                    "Docker terdeteksi di ${server.name}, tetapi belum ada container.",
                                    "Muat Ulang"
                                ) { loadContainers(force = true) }
                            )
                        } else {
                            listView.visibility = View.VISIBLE
                        }
                    }
                }
            }
        }
    }

    private fun applyContainerFilter() {
        filteredContainers = DockerUiState.filterContainers(allContainers, searchInput.text.toString())
        adapter.notifyDataSetChanged()
    }

    private fun applyNetworkFilter() {
        filteredNetworks = DockerUiState.filterNetworks(allNetworks, searchInput.text.toString())
        adapter.notifyDataSetChanged()
    }

    // ==================== CONNECTION PROBE & ACTIVE ROUTE BADGE ====================

    private fun renderRouteBadge() {
        val model = DockerUiState.routeBadge(activeProbe, probing)
        routeBadgeView.text = model.label
        val (bg, fg) = when (model.tone) {
            BadgeTone.POSITIVE -> UiKit.COLOR_GREEN_BG to UiKit.COLOR_GREEN
            BadgeTone.INFO -> UiKit.COLOR_ACCENT_DARK to Color.WHITE
            BadgeTone.WARNING -> UiKit.COLOR_AMBER_BG to UiKit.COLOR_AMBER
            BadgeTone.DANGER -> UiKit.COLOR_RED_BG to 0xFFFCA5A5.toInt()
            BadgeTone.NEUTRAL -> UiKit.COLOR_SURFACE_ALT to UiKit.COLOR_TEXT_SECONDARY
        }
        routeBadgeView.background = UiKit.roundedBg(ctx, bg, 20)
        routeBadgeView.setTextColor(fg)

        val p = activeProbe
        routeDetailText.text = when {
            probing && p == null -> "Mendeteksi Docker via SSH & docker_commander_server (:8099)…"
            p == null -> "Ketuk untuk melihat detail probe jalur Docker"
            p.dockerVersion.isNotBlank() -> "${p.dockerVersion} • Ketuk untuk detail"
            else -> p.detail
        }
    }

    fun runConnectionProbe(forceRefresh: Boolean = true) {
        val server = prefs.getSelectedServer() ?: return
        if (probing && !forceRefresh) return
        probing = true
        renderRouteBadge()

        val targetServerId = server.id
        executor.execute {
            val res = dockerService.probeConnection(server, forceRefresh = forceRefresh)
            mainHandler.post {
                probing = false
                if (prefs.getSelectedServer()?.id != targetServerId) return@post
                when (res) {
                    is SshResult.Success -> {
                        activeProbe = res.data
                        renderRouteBadge()
                    }
                    is SshResult.Failure -> {
                        activeProbe = DockerProbeResult(
                            serverId = server.id,
                            route = id.sshku.app.model.DockerRoute.UNAVAILABLE,
                            dockerAvailable = false,
                            dockerDaemonReady = false,
                            detail = "${res.error.title}: ${res.error.cause}"
                        )
                        renderRouteBadge()
                    }
                }
            }
        }
    }

    private fun showProbeDetailDialog() {
        val server = prefs.getSelectedServer() ?: return
        val p = activeProbe
        val body = if (p == null) {
            "Belum ada hasil probe untuk server '${server.name}'. Tekan 'Probe Ulang' untuk mendeteksi Docker dan docker_commander_server."
        } else {
            buildString {
                append("Server        : ").append(server.name).append(" (").append(server.displayEndpoint()).append(")\n")
                append("Backend aktif : ").append(dockerService.backendId).append('\n')
                append("Jalur aktif   : ").append(p.route.badgeLabel).append('\n')
                append("Docker CLI    : ").append(if (p.dockerAvailable) "Tersedia (${p.dockerVersion.ifBlank { "terdeteksi" }})" else "Tidak ditemukan").append('\n')
                append("Docker Daemon : ").append(if (p.dockerDaemonReady) "Aktif & siap" else "Tidak aktif / izin ditolak").append('\n')
                append("Commander     : ").append(
                    if (p.commanderDetected) "Terdeteksi (${p.commanderProcessInfo.ifBlank { "port ${p.commanderPort}" }})"
                    else "Tidak terdeteksi (port ${p.commanderPort} & proses)"
                ).append('\n')
                append("Waktu probe   : ").append(timeFmt.format(Date(p.probedAtMs))).append("\n\n")
                append("Catatan jalur:\n").append(p.detail)
            }
        }
        val tv = UiKit.makeText(ctx, body, 12f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
            setTextIsSelectable(true)
            val pad = UiKit.dp(ctx, 14)
            setPadding(pad, pad, pad, pad)
        }
        AlertDialog.Builder(ctx)
            .setTitle("Docker Connection Probe")
            .setView(ScrollView(ctx).apply { addView(tv) })
            .setPositiveButton("Probe Ulang") { _, _ -> runConnectionProbe(forceRefresh = true) }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun renderContainerCard(c: DockerContainer): View {
        val running = c.isRunning()
        val canExec = TierPolicy.isFeatureAllowed(prefs.getTier(), FeatureGate.DOCKER_EXEC)
        val card = UiKit.makeCard(ctx, 12)

        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(
            UiKit.makeText(ctx, c.name, 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        )
        val stateLabel = c.state.ifBlank { if (running) "running" else "stopped" }
        val stateBg = when {
            running -> UiKit.COLOR_GREEN_BG
            stateLabel.equals("paused", ignoreCase = true) -> UiKit.COLOR_AMBER_BG
            else -> UiKit.COLOR_SURFACE_ALT
        }
        val stateColor = when {
            running -> UiKit.COLOR_GREEN
            stateLabel.equals("paused", ignoreCase = true) -> UiKit.COLOR_AMBER
            else -> UiKit.COLOR_TEXT_SECONDARY
        }
        topRow.addView(UiKit.makeBadge(ctx, stateLabel, stateBg, stateColor))
        card.addView(topRow)

        card.addView(
            UiKit.makeText(ctx, "Image: ${c.image}", 12f, UiKit.COLOR_TEXT_SECONDARY, mono = true).apply {
                setPadding(0, UiKit.dp(ctx, 4), 0, 0)
            }
        )
        card.addView(
            UiKit.makeText(ctx, "ID: ${c.shortId} • ${c.status}", 12f, UiKit.COLOR_TEXT_SECONDARY).apply {
                setPadding(0, UiKit.dp(ctx, 2), 0, 0)
            }
        )
        if (c.ports.isNotBlank()) {
            card.addView(
                UiKit.makeText(ctx, "Ports: ${c.ports}", 11f, UiKit.COLOR_ACCENT, mono = true).apply {
                    setPadding(0, UiKit.dp(ctx, 2), 0, 0)
                }
            )
        }

        val actionRow1 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 10), 0, 0)
        }
        actionRow1.addView(
            UiKit.makeButton(ctx, "Start", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                confirmContainerAction(c, DockerAction.START)
            }
        )
        UiKit.addSpacer(actionRow1, ctx, widthDp = 6)
        actionRow1.addView(
            UiKit.makeButton(ctx, "Stop", UiKit.COLOR_AMBER_BG, UiKit.COLOR_AMBER, small = true) {
                confirmContainerAction(c, DockerAction.STOP)
            }
        )
        UiKit.addSpacer(actionRow1, ctx, widthDp = 6)
        actionRow1.addView(
            UiKit.makeButton(ctx, "Restart", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
                confirmContainerAction(c, DockerAction.RESTART)
            }
        )
        card.addView(actionRow1)

        val actionRow2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 6), 0, 0)
        }
        actionRow2.addView(
            UiKit.makeButton(ctx, "Logs", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = true) {
                openLogsDialog(c)
            }
        )
        UiKit.addSpacer(actionRow2, ctx, widthDp = 6)
        actionRow2.addView(
            UiKit.makeButton(
                ctx,
                if (canExec) "Exec" else "Exec [Pro]",
                if (canExec) UiKit.COLOR_SURFACE_ALT else UiKit.COLOR_AMBER_BG,
                if (canExec) UiKit.COLOR_GREEN else UiKit.COLOR_AMBER,
                small = true
            ) {
                if (!canExec) {
                    onOpenPaywall(Tier.PRO)
                } else {
                    openExecDialog(c)
                }
            }
        )
        UiKit.addSpacer(actionRow2, ctx, widthDp = 6)
        actionRow2.addView(
            UiKit.makeButton(ctx, "Hapus (rm)", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                confirmContainerAction(c, DockerAction.REMOVE)
            }
        )
        card.addView(actionRow2)
        return card
    }

    private fun confirmContainerAction(container: DockerContainer, action: DockerAction) {
        val isRunningRemove = action == DockerAction.REMOVE && container.isRunning()
        val message = when (action) {
            DockerAction.START -> "Jalankan container '${container.name}' (${container.shortId})?"
            DockerAction.STOP -> "Hentikan container '${container.name}' (${container.shortId})?"
            DockerAction.RESTART -> "Muat ulang container '${container.name}' (${container.shortId})?"
            DockerAction.REMOVE -> if (isRunningRemove) {
                "Container '${container.name}' (${container.shortId}) sedang BERJALAN.\n\nHapus paksa (docker rm -f)? Aksi ini tidak dapat dibatalkan."
            } else {
                "Hapus permanen container '${container.name}' (${container.shortId})?"
            }
        }

        AlertDialog.Builder(ctx)
            .setTitle("Konfirmasi ${action.label} Container")
            .setMessage(message)
            .setNegativeButton("Batal", null)
            .setPositiveButton(if (isRunningRemove) "Hapus Paksa" else action.label) { _, _ ->
                executeContainerAction(container, action, isRunningRemove)
            }
            .show()
    }

    private fun executeContainerAction(container: DockerContainer, action: DockerAction, forceRemove: Boolean) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Menjalankan docker ${action.commandWord} pada '${container.name}'…"))
        executor.execute {
            val res = dockerService.performAction(server, container, action, forceRemove)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "${action.label} '${container.name}' berhasil", Toast.LENGTH_SHORT).show()
                        loadContainers(force = true)
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                res.error,
                                onRetry = { executeContainerAction(container, action, forceRemove) },
                                onTrustHostKey = { m -> onTrustHostKey(m) { executeContainerAction(container, action, forceRemove) } }
                            )
                        )
                    }
                }
            }
        }
    }

    private fun openLogsDialog(container: DockerContainer) {
        val server = prefs.getSelectedServer() ?: return
        val holder = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 12)
            setPadding(p, p, p, p)
        }
        val logText = UiKit.makeText(ctx, "Memuat 200 baris log terakhir…", 11.5f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
            setTextIsSelectable(true)
            val p = UiKit.dp(ctx, 10)
            setPadding(p, p, p, p)
        }
        val errBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(ctx).apply {
            setBackgroundColor(UiKit.COLOR_CONSOLE_BG)
            addView(logText)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 350))
        }
        holder.addView(errBox)
        holder.addView(scroll)

        fun fetchLogs() {
            errBox.removeAllViews()
            logText.text = "Memuat 200 baris log terakhir untuk '${container.name}'…"
            executor.execute {
                val res = dockerService.getLogs(server, container, 200)
                mainHandler.post {
                    when (res) {
                        is SshResult.Success -> {
                            logText.text = res.data.ifBlank { "(Belum ada output log)" }
                            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                        }
                        is SshResult.Failure -> {
                            logText.text = ""
                            errBox.addView(UiKit.makeErrorCard(ctx, res.error) { fetchLogs() })
                        }
                    }
                }
            }
        }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Logs: ${container.name} (--tail 200)")
            .setView(holder)
            .setNeutralButton("Salin", null)
            .setPositiveButton("Muat Ulang", null)
            .setNegativeButton("Tutup", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                UiKit.copyToClipboard(ctx, "Docker Logs", logText.text.toString())
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { fetchLogs() }
            fetchLogs()
        }
        dialog.show()
    }

    // ==================== CONTAINER EXEC (PRO) ====================

    private fun openExecDialog(container: DockerContainer) {
        val server = prefs.getSelectedServer() ?: return
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 14)
            setPadding(p, p, p, p)
        }
        val cmdInput = UiKit.makeInput(ctx, "Perintah di container, mis. ls -la atau env", "ls -la")
        val outText = UiKit.makeText(ctx, "Output akan tampil di sini…", 11.5f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
            setTextIsSelectable(true)
            val p = UiKit.dp(ctx, 10)
            setPadding(p, p, p, p)
        }
        val errBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        fun runExec(cmd: String) {
            errBox.removeAllViews()
            outText.text = "Menjalankan '$cmd' di ${container.name}…"
            executor.execute {
                val res = dockerService.execInContainer(server, container, cmd)
                mainHandler.post {
                    when (res) {
                        is SshResult.Success -> {
                            val o = res.data
                            val sb = StringBuilder("$ $cmd  [exit ${o.exitCode}]\n")
                            if (o.stdout.isNotBlank()) sb.append(o.stdout.trimEnd())
                            if (o.stderr.isNotBlank()) {
                                sb.append("\n--- stderr ---\n").append(o.stderr.trimEnd())
                            }
                            outText.text = sb.toString()
                        }
                        is SshResult.Failure -> {
                            outText.text = ""
                            errBox.addView(UiKit.makeErrorCard(ctx, res.error) { runExec(cmd) })
                        }
                    }
                }
            }
        }

        val inputRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(cmdInput, UiKit.lpWeight(1f, horizontal = true))
            UiKit.addSpacer(this, ctx, widthDp = 6)
            addView(UiKit.makeButton(ctx, "Jalankan", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = true) {
                runExec(cmdInput.text.toString())
            })
        }
        box.addView(inputRow, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))

        val presetsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (pCmd in listOf("ls -la", "env", "ps aux", "cat /etc/os-release")) {
            presetsRow.addView(
                UiKit.makeButton(ctx, pCmd, UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_SECONDARY, small = true) {
                    cmdInput.setText(pCmd)
                    runExec(pCmd)
                }
            )
            UiKit.addSpacer(presetsRow, ctx, widthDp = 6)
        }
        box.addView(HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(presetsRow)
        }, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        box.addView(errBox)
        val scroll = ScrollView(ctx).apply {
            setBackgroundColor(UiKit.COLOR_CONSOLE_BG)
            addView(outText)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 260))
        }
        box.addView(scroll)

        AlertDialog.Builder(ctx)
            .setTitle("Exec: ${container.name}")
            .setView(box)
            .setNeutralButton("Salin Output") { _, _ ->
                UiKit.copyToClipboard(ctx, "Docker Exec", outText.text.toString())
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // ==================== IMAGES (PRO) ====================

    private fun loadImages() {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        listView.visibility = View.GONE
        stateHost.addView(UiKit.makeLoadingView(ctx, "Mengambil daftar Docker Images dari ${server.name}…"))

        executor.execute {
            val res = dockerService.listImages(server)
            mainHandler.post {
                if (activeSubTab != DockerSubTab.IMAGES) return@post
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        images = res.data
                        adapter.notifyDataSetChanged()
                        if (images.isEmpty()) {
                            listView.visibility = View.GONE
                            stateHost.addView(
                                UiKit.makeEmptyState(
                                    ctx,
                                    "Belum Ada Image",
                                    "Belum ada Docker image lokal di ${server.name}. Gunakan tombol '+ Pull Image' untuk mengunduh image.",
                                    "+ Pull Image"
                                ) { showPullImageDialog() }
                            )
                        } else {
                            listView.visibility = View.VISIBLE
                        }
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                res.error,
                                onRetry = { loadImages() },
                                onTrustHostKey = { m -> onTrustHostKey(m) { loadImages() } }
                            )
                        )
                    }
                }
            }
        }
    }

    private fun renderImageCard(img: DockerImage): View {
        val card = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, img.displayName(), 14.5f, UiKit.COLOR_TEXT_PRIMARY, bold = true, mono = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
            }
        )
        top.addView(UiKit.makeBadge(ctx, img.size, UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT))
        card.addView(top)

        card.addView(
            UiKit.makeText(ctx, "ID: ${img.shortId} • ${img.createdSince}", 11.5f, UiKit.COLOR_TEXT_SECONDARY).apply {
                setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 8))
            }
        )

        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(
            UiKit.makeButton(ctx, "Hapus (rmi)", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                confirmRemoveImage(img)
            }
        )
        if (TierPolicy.isFeatureAllowed(prefs.getTier(), FeatureGate.DOCKER_WIZARD)) {
            UiKit.addSpacer(row, ctx, widthDp = 6)
            row.addView(
                UiKit.makeButton(ctx, "Buat Container", UiKit.COLOR_PURPLE_BG, Color.WHITE, small = true) {
                    openCreationWizardDialog(DockerCreateSpec(image = img.displayName(), containerName = ""))
                }
            )
        }
        card.addView(row)
        return card
    }

    private fun showPullImageDialog() {
        val server = prefs.getSelectedServer() ?: return
        val input = UiKit.makeInput(ctx, "Contoh: nginx:alpine atau redis:7")
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Masukkan nama image (repository:tag) untuk di-pull ke ${server.name}:", 12.5f, UiKit.COLOR_TEXT_SECONDARY))
            UiKit.addSpacer(this, ctx, heightDp = 8)
            addView(input, UiKit.lpMatchWrap())
        }
        AlertDialog.Builder(ctx)
            .setTitle("Pull Docker Image")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Pull") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(ctx, "Nama image wajib diisi", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                executePullImage(name)
            }
            .show()
    }

    private fun executePullImage(imageName: String) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Menjalankan docker pull '$imageName'… (bisa memakan waktu)"))
        executor.execute {
            val res = dockerService.pullImage(server, imageName)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Image '$imageName' berhasil di-pull", Toast.LENGTH_LONG).show()
                        loadImages()
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executePullImage(imageName) })
                    }
                }
            }
        }
    }

    private fun confirmRemoveImage(img: DockerImage) {
        val forceBox = CheckBox(ctx).apply {
            text = "Hapus paksa (docker rmi -f)"
            setTextColor(UiKit.COLOR_TEXT_SECONDARY)
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Hapus image '${img.displayName()}' (ID: ${img.shortId}) dari server?", 13f, UiKit.COLOR_TEXT_PRIMARY))
            UiKit.addSpacer(this, ctx, heightDp = 8)
            addView(forceBox)
        }
        AlertDialog.Builder(ctx)
            .setTitle("Konfirmasi Hapus Image")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ ->
                executeRemoveImage(img, forceBox.isChecked)
            }
            .show()
    }

    private fun executeRemoveImage(img: DockerImage, force: Boolean) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Menghapus image '${img.displayName()}'…"))
        executor.execute {
            val res = dockerService.removeImage(server, img, force)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Image '${img.displayName()}' dihapus", Toast.LENGTH_SHORT).show()
                        loadImages()
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeRemoveImage(img, force) })
                    }
                }
            }
        }
    }

    // ==================== VOLUMES (PRO, READ-ONLY) ====================

    private fun loadVolumes() {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        listView.visibility = View.GONE
        stateHost.addView(UiKit.makeLoadingView(ctx, "Mengambil daftar Docker Volumes dari ${server.name}…"))
        executor.execute {
            val res = dockerService.listVolumes(server)
            mainHandler.post {
                if (activeSubTab != DockerSubTab.VOLUMES) return@post
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        volumes = res.data
                        adapter.notifyDataSetChanged()
                        if (volumes.isEmpty()) {
                            listView.visibility = View.GONE
                            stateHost.addView(
                                UiKit.makeEmptyState(
                                    ctx,
                                    "Belum Ada Volume",
                                    "Tidak ada Docker volume yang terdaftar di ${server.name}.",
                                    "Muat Ulang"
                                ) { loadVolumes() }
                            )
                        } else {
                            listView.visibility = View.VISIBLE
                        }
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                res.error,
                                onRetry = { loadVolumes() },
                                onTrustHostKey = { m -> onTrustHostKey(m) { loadVolumes() } }
                            )
                        )
                    }
                }
            }
        }
    }

    private fun renderVolumeCard(vol: DockerVolume): View {
        val card = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, vol.name, 14f, UiKit.COLOR_TEXT_PRIMARY, bold = true, mono = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
            }
        )
        top.addView(UiKit.makeBadge(ctx, vol.driver, UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_AMBER))
        card.addView(top)
        if (vol.mountpoint.isNotBlank()) {
            card.addView(
                UiKit.makeText(ctx, vol.mountpoint, 11f, UiKit.COLOR_TEXT_SECONDARY, mono = true).apply {
                    setPadding(0, UiKit.dp(ctx, 4), 0, 0)
                }
            )
        }
        card.addView(
            UiKit.makeText(ctx, "Mode baca • Ketuk untuk docker volume inspect", 11f, UiKit.COLOR_ACCENT).apply {
                setPadding(0, UiKit.dp(ctx, 6), 0, 0)
            }
        )
        card.setOnClickListener { openVolumeInspectDialog(vol) }
        return card
    }

    private fun openVolumeInspectDialog(vol: DockerVolume) {
        val server = prefs.getSelectedServer() ?: return
        val tv = UiKit.makeText(ctx, "Memuat docker volume inspect '${vol.name}'…", 11.5f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
            setTextIsSelectable(true)
            val p = UiKit.dp(ctx, 12)
            setPadding(p, p, p, p)
        }
        val scroll = ScrollView(ctx).apply {
            setBackgroundColor(UiKit.COLOR_CONSOLE_BG)
            addView(tv)
        }
        AlertDialog.Builder(ctx)
            .setTitle("Volume: ${vol.name}")
            .setView(scroll)
            .setNeutralButton("Salin") { _, _ -> UiKit.copyToClipboard(ctx, "Volume Inspect", tv.text.toString()) }
            .setNegativeButton("Tutup", null)
            .show()

        executor.execute {
            val res = dockerService.inspectVolume(server, vol.name)
            mainHandler.post {
                tv.text = when (res) {
                    is SshResult.Success -> res.data
                    is SshResult.Failure -> "Gagal: ${res.error.cause}\n${res.error.detail}"
                }
            }
        }
    }

    // ==================== NETWORKS MANAGEMENT (PRO) ====================

    private fun loadNetworks() {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        listView.visibility = View.GONE
        stateHost.addView(UiKit.makeLoadingView(ctx, "Mengambil daftar Docker Networks dari ${server.name}…"))
        executor.execute {
            val res = dockerService.listNetworks(server)
            mainHandler.post {
                if (activeSubTab != DockerSubTab.NETWORKS) return@post
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        allNetworks = res.data
                        applyNetworkFilter()
                        if (allNetworks.isEmpty()) {
                            listView.visibility = View.GONE
                            stateHost.addView(
                                UiKit.makeEmptyState(
                                    ctx,
                                    "Belum Ada Network",
                                    "Tidak ada Docker network yang ditemukan di ${server.name}.",
                                    "+ Buat Network"
                                ) { showCreateNetworkDialog() }
                            )
                        } else {
                            listView.visibility = View.VISIBLE
                        }
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                res.error,
                                onRetry = { loadNetworks() },
                                onTrustHostKey = { m -> onTrustHostKey(m) { loadNetworks() } }
                            )
                        )
                    }
                }
            }
        }
    }

    private fun renderNetworkCard(net: DockerNetwork): View {
        val card = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, net.name, 14.5f, UiKit.COLOR_TEXT_PRIMARY, bold = true, mono = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        )
        top.addView(UiKit.makeBadge(ctx, net.driver, UiKit.COLOR_ACCENT_DARK, Color.WHITE))
        UiKit.addSpacer(top, ctx, widthDp = 6)
        top.addView(UiKit.makeBadge(ctx, net.scope, UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_SECONDARY))
        card.addView(top)

        val flags = buildList {
            add("ID: ${net.shortId}")
            if (net.isBuiltIn()) add("bawaan")
            if (net.internal) add("internal")
            if (net.ipv6) add("IPv6")
        }.joinToString(" • ")
        card.addView(
            UiKit.makeText(ctx, flags, 11.5f, UiKit.COLOR_TEXT_SECONDARY, mono = true).apply {
                setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 8))
            }
        )

        val row1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(
            UiKit.makeButton(ctx, "Inspect", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
                openNetworkInspectDialog(net)
            }
        )
        UiKit.addSpacer(row1, ctx, widthDp = 6)
        row1.addView(
            UiKit.makeButton(ctx, "Connect", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                showNetworkConnectDialog(net)
            }
        )
        UiKit.addSpacer(row1, ctx, widthDp = 6)
        row1.addView(
            UiKit.makeButton(ctx, "Disconnect", UiKit.COLOR_AMBER_BG, UiKit.COLOR_AMBER, small = true) {
                showNetworkDisconnectDialog(net)
            }
        )
        card.addView(row1)

        if (DockerUiState.canDeleteNetwork(net)) {
            val row2 = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, UiKit.dp(ctx, 6), 0, 0)
            }
            row2.addView(
                UiKit.makeButton(ctx, "Hapus Network (rm)", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                    confirmRemoveNetwork(net)
                }
            )
            card.addView(row2)
        }
        return card
    }

    private fun openNetworkInspectDialog(net: DockerNetwork) {
        val server = prefs.getSelectedServer() ?: return
        val summaryTv = UiKit.makeText(ctx, "Memuat container terhubung…", 12f, UiKit.COLOR_ACCENT, mono = true).apply {
            setPadding(0, 0, 0, UiKit.dp(ctx, 8))
        }
        val jsonTv = UiKit.makeText(ctx, "Menjalankan docker network inspect '${net.name}'…", 11.5f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
            setTextIsSelectable(true)
            val p = UiKit.dp(ctx, 10)
            setPadding(p, p, p, p)
        }
        val holder = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 12)
            setPadding(p, p, p, p)
            addView(summaryTv)
            addView(
                ScrollView(ctx).apply {
                    setBackgroundColor(UiKit.COLOR_CONSOLE_BG)
                    addView(jsonTv)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 320))
                }
            )
        }

        AlertDialog.Builder(ctx)
            .setTitle("Inspect Network: ${net.name}")
            .setView(holder)
            .setNeutralButton("Salin JSON") { _, _ -> UiKit.copyToClipboard(ctx, "Network Inspect", jsonTv.text.toString()) }
            .setNegativeButton("Tutup", null)
            .show()

        executor.execute {
            val res = dockerService.inspectNetwork(server, net.id.ifBlank { net.name })
            mainHandler.post {
                when (res) {
                    is SshResult.Success -> {
                        val attached = DockerService.parseNetworkAttachedContainers(res.data)
                        summaryTv.text = if (attached.isEmpty()) {
                            "Container terhubung: 0"
                        } else {
                            "Container terhubung (${attached.size}): " +
                                attached.joinToString(", ") {
                                    if (it.ipv4Address.isNotBlank()) "${it.containerName} (${it.ipv4Address})" else it.containerName
                                }
                        }
                        jsonTv.text = res.data
                    }
                    is SshResult.Failure -> {
                        summaryTv.text = "Gagal inspect network"
                        jsonTv.text = "${res.error.title}: ${res.error.cause}\n${res.error.detail}"
                    }
                }
            }
        }
    }

    private fun showCreateNetworkDialog() {
        val server = prefs.getSelectedServer() ?: return
        val nameInput = UiKit.makeInput(ctx, "Contoh: app-net")
        val driverInput = UiKit.makeInput(ctx, "bridge / overlay / macvlan / ipvlan", "bridge")
        val subnetInput = UiKit.makeInput(ctx, "Opsional CIDR, mis. 172.28.0.0/16")
        val gatewayInput = UiKit.makeInput(ctx, "Opsional gateway, mis. 172.28.0.1")
        val internalBox = CheckBox(ctx).apply {
            text = "Mode --internal (isolasi tanpa akses keluar)"
            setTextColor(UiKit.COLOR_TEXT_SECONDARY)
        }

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Server: ${server.name}", 11.5f, UiKit.COLOR_ACCENT, mono = true))
            UiKit.addSpacer(this, ctx, heightDp = 8)
            addView(UiKit.makeText(ctx, "Nama Network *", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(nameInput, UiKit.lpMatchWrap(topDp = 4, bottomDp = 8, ctx = ctx))
            addView(UiKit.makeText(ctx, "Driver", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(driverInput, UiKit.lpMatchWrap(topDp = 4, bottomDp = 8, ctx = ctx))
            addView(UiKit.makeText(ctx, "Subnet CIDR (opsional)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(subnetInput, UiKit.lpMatchWrap(topDp = 4, bottomDp = 8, ctx = ctx))
            addView(UiKit.makeText(ctx, "Gateway (opsional)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
            addView(gatewayInput, UiKit.lpMatchWrap(topDp = 4, bottomDp = 8, ctx = ctx))
            addView(internalBox)
        }

        AlertDialog.Builder(ctx)
            .setTitle("Buat Docker Network Baru")
            .setView(ScrollView(ctx).apply { addView(box) })
            .setNegativeButton("Batal", null)
            .setPositiveButton("Buat Network") { _, _ ->
                val spec = DockerNetworkCreateSpec(
                    name = nameInput.text.toString().trim(),
                    driver = driverInput.text.toString().trim().ifBlank { "bridge" },
                    subnet = subnetInput.text.toString().trim(),
                    gateway = gatewayInput.text.toString().trim(),
                    internal = internalBox.isChecked
                )
                try {
                    DockerService.buildCreateNetworkCommand(spec)
                } catch (e: IllegalArgumentException) {
                    Toast.makeText(ctx, e.message ?: "Input network tidak valid", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                executeCreateNetwork(spec)
            }
            .show()
    }

    private fun executeCreateNetwork(spec: DockerNetworkCreateSpec) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Membuat network '${spec.name}' di ${server.name}…"))
        executor.execute {
            val res = dockerService.createNetwork(server, spec)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Network '${spec.name}' berhasil dibuat", Toast.LENGTH_SHORT).show()
                        loadNetworks()
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeCreateNetwork(spec) })
                    }
                }
            }
        }
    }

    private fun confirmRemoveNetwork(net: DockerNetwork) {
        AlertDialog.Builder(ctx)
            .setTitle("Konfirmasi Hapus Network")
            .setMessage("Hapus permanen Docker network '${net.name}' (${net.shortId}, driver ${net.driver})?\n\nPastikan tidak ada container aktif yang masih terhubung.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ ->
                executeRemoveNetwork(net)
            }
            .show()
    }

    private fun executeRemoveNetwork(net: DockerNetwork) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Menghapus network '${net.name}'…"))
        executor.execute {
            val res = dockerService.removeNetwork(server, net)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Network '${net.name}' dihapus", Toast.LENGTH_SHORT).show()
                        loadNetworks()
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeRemoveNetwork(net) })
                    }
                }
            }
        }
    }

    private fun showNetworkConnectDialog(net: DockerNetwork) {
        val server = prefs.getSelectedServer() ?: return
        val input = UiKit.makeInput(ctx, "Nama atau ID container (mis. web-1)")
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Hubungkan container ke network '${net.name}':", 12.5f, UiKit.COLOR_TEXT_SECONDARY))
            UiKit.addSpacer(this, ctx, heightDp = 8)
            addView(input, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        }
        val knownContainers = allContainers.ifEmpty { prefs.getDockerCache(server.id)?.containers.orEmpty() }
        if (knownContainers.isNotEmpty()) {
            box.addView(UiKit.makeText(ctx, "Pilih cepat dari container server ini:", 11.5f, UiKit.COLOR_ACCENT, bold = true))
            val chipRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in knownContainers.take(12)) {
                chipRow.addView(
                    UiKit.makeButton(ctx, c.name, UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                        input.setText(c.name)
                    }
                )
                UiKit.addSpacer(chipRow, ctx, widthDp = 6)
            }
            box.addView(
                HorizontalScrollView(ctx).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(chipRow)
                },
                UiKit.lpMatchWrap(topDp = 6, ctx = ctx)
            )
        }

        AlertDialog.Builder(ctx)
            .setTitle("Connect ke Network '${net.name}'")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Connect") { _, _ ->
                val target = input.text.toString().trim()
                if (target.isEmpty()) {
                    Toast.makeText(ctx, "Nama/ID container wajib diisi", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                AlertDialog.Builder(ctx)
                    .setTitle("Konfirmasi Connect Container")
                    .setMessage("Hubungkan container '$target' ke network '${net.name}'?")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Ya, Connect") { _, _ ->
                        executeNetworkConnect(net, target)
                    }
                    .show()
            }
            .show()
    }

    private fun executeNetworkConnect(net: DockerNetwork, containerTarget: String) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Menghubungkan '$containerTarget' ke '${net.name}'…"))
        executor.execute {
            val res = dockerService.connectContainerToNetwork(server, net.name, containerTarget)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Container '$containerTarget' terhubung ke '${net.name}'", Toast.LENGTH_LONG).show()
                        loadNetworks()
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeNetworkConnect(net, containerTarget) })
                    }
                }
            }
        }
    }

    private fun showNetworkDisconnectDialog(net: DockerNetwork) {
        val server = prefs.getSelectedServer() ?: return
        val input = UiKit.makeInput(ctx, "Nama atau ID container yang terhubung")
        val forceBox = CheckBox(ctx).apply {
            text = "Putus paksa (-f / --force)"
            setTextColor(UiKit.COLOR_TEXT_SECONDARY)
        }
        val attachedHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        attachedHost.addView(UiKit.makeText(ctx, "Memuat container terhubung…", 11.5f, UiKit.COLOR_TEXT_SECONDARY))

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Putuskan container dari network '${net.name}':", 12.5f, UiKit.COLOR_TEXT_SECONDARY))
            UiKit.addSpacer(this, ctx, heightDp = 8)
            addView(input, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
            addView(forceBox, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
            addView(attachedHost, UiKit.lpMatchWrap())
        }

        executor.execute {
            val res = dockerService.inspectNetwork(server, net.id.ifBlank { net.name })
            mainHandler.post {
                attachedHost.removeAllViews()
                if (res is SshResult.Success) {
                    val attached = DockerService.parseNetworkAttachedContainers(res.data)
                    if (attached.isEmpty()) {
                        attachedHost.addView(UiKit.makeText(ctx, "Belum ada container terhubung di network ini.", 11.5f, UiKit.COLOR_AMBER))
                    } else {
                        attachedHost.addView(UiKit.makeText(ctx, "Container terhubung (ketuk untuk memilih):", 11.5f, UiKit.COLOR_ACCENT, bold = true))
                        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                        for (a in attached) {
                            row.addView(
                                UiKit.makeButton(ctx, a.containerName, UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                                    input.setText(a.containerName)
                                }
                            )
                            UiKit.addSpacer(row, ctx, widthDp = 6)
                        }
                        attachedHost.addView(
                            HorizontalScrollView(ctx).apply {
                                isHorizontalScrollBarEnabled = false
                                addView(row)
                            },
                            UiKit.lpMatchWrap(topDp = 6, ctx = ctx)
                        )
                    }
                } else {
                    attachedHost.addView(UiKit.makeText(ctx, "Ketik nama/ID container secara manual.", 11.5f, UiKit.COLOR_TEXT_SECONDARY))
                }
            }
        }

        AlertDialog.Builder(ctx)
            .setTitle("Disconnect dari Network '${net.name}'")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Disconnect") { _, _ ->
                val target = input.text.toString().trim()
                if (target.isEmpty()) {
                    Toast.makeText(ctx, "Nama/ID container wajib diisi", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val force = forceBox.isChecked
                AlertDialog.Builder(ctx)
                    .setTitle("Konfirmasi Disconnect Container")
                    .setMessage("Putuskan container '$target' dari network '${net.name}'${if (force) " (paksa -f)" else ""}?")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Ya, Disconnect") { _, _ ->
                        executeNetworkDisconnect(net, target, force)
                    }
                    .show()
            }
            .show()
    }

    private fun executeNetworkDisconnect(net: DockerNetwork, containerTarget: String, force: Boolean) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Memutus '$containerTarget' dari '${net.name}'…"))
        executor.execute {
            val res = dockerService.disconnectContainerFromNetwork(server, net.name, containerTarget, force)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Container '$containerTarget' diputus dari '${net.name}'", Toast.LENGTH_LONG).show()
                        loadNetworks()
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeNetworkDisconnect(net, containerTarget, force) })
                    }
                }
            }
        }
    }

    // ==================== STATS POLLING (PREMIUM, PAUSES IN BACKGROUND) ====================

    private fun startStatsPollingIfEligible(immediate: Boolean = false) {
        stopStatsPolling()
        val eligible = DockerUiState.shouldPollStats(
            tabVisible = tabVisible,
            appInForeground = appInForeground,
            isStatsTab = activeSubTab == DockerSubTab.STATS,
            pollingEnabled = statsPollingEnabled,
            tier = prefs.getTier(),
            hasServer = prefs.getSelectedServer() != null
        )
        if (!eligible) return

        mainHandler.postDelayed(statsPollRunnable, if (immediate) 50L else STATS_POLL_INTERVAL_MS)
    }

    private fun stopStatsPolling() {
        mainHandler.removeCallbacks(statsPollRunnable)
    }

    private fun pollStatsOnce() {
        if (!tabVisible || !appInForeground || activeSubTab != DockerSubTab.STATS || !statsPollingEnabled) return
        val server = prefs.getSelectedServer() ?: return
        if (statsPollInFlight) {
            mainHandler.postDelayed(statsPollRunnable, STATS_POLL_INTERVAL_MS)
            return
        }
        statsPollInFlight = true
        if (stats.isEmpty()) {
            stateHost.removeAllViews()
            stateHost.addView(UiKit.makeLoadingView(ctx, "Mengambil metrik CPU/RAM container…"))
        }

        executor.execute {
            val res = dockerService.getContainerStats(server)
            mainHandler.post {
                statsPollInFlight = false
                if (!tabVisible || !appInForeground || activeSubTab != DockerSubTab.STATS) return@post
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        stats = res.data
                        adapter.notifyDataSetChanged()
                        if (stats.isEmpty()) {
                            listView.visibility = View.GONE
                            stateHost.addView(
                                UiKit.makeEmptyState(
                                    ctx,
                                    "Tidak Ada Container Berjalan",
                                    "docker stats hanya menampilkan container yang sedang aktif berjalan.",
                                    "Muat Ulang"
                                ) { startStatsPollingIfEligible(immediate = true) }
                            )
                        } else {
                            listView.visibility = View.VISIBLE
                            cacheBanner.visibility = View.VISIBLE
                            cacheBanner.text = "Terakhir diperbarui: ${timeFmt.format(Date())} • ${stats.size} container aktif"
                        }
                        if (statsPollingEnabled && appInForeground && tabVisible) {
                            mainHandler.postDelayed(statsPollRunnable, STATS_POLL_INTERVAL_MS)
                        }
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                res.error,
                                onRetry = { startStatsPollingIfEligible(immediate = true) },
                                onTrustHostKey = { m -> onTrustHostKey(m) { startStatsPollingIfEligible(immediate = true) } }
                            )
                        )
                    }
                }
            }
        }
    }

    private fun renderStatCard(s: DockerContainerStat): View {
        val card = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, s.name, 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
            }
        )
        top.addView(UiKit.makeBadge(ctx, "CPU ${s.cpuPerc}", UiKit.COLOR_ACCENT_DARK, Color.WHITE))
        UiKit.addSpacer(top, ctx, widthDp = 6)
        top.addView(UiKit.makeBadge(ctx, "RAM ${s.memPerc}", UiKit.COLOR_PURPLE_BG, UiKit.COLOR_PURPLE))
        card.addView(top)

        card.addView(
            UiKit.makeText(
                ctx,
                "Memori : ${s.memUsage}\nNet I/O: ${s.netIO}   •   Block I/O: ${s.blockIO}\nPIDs   : ${s.pids}",
                11.5f,
                UiKit.COLOR_TEXT_SECONDARY,
                mono = true
            ).apply { setPadding(0, UiKit.dp(ctx, 6), 0, 0) }
        )
        return card
    }

    // ==================== COMPOSE (PREMIUM) ====================

    private fun loadComposeProjects() {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        listView.visibility = View.GONE
        stateHost.addView(UiKit.makeLoadingView(ctx, "Mendeteksi project Docker Compose di ${server.name}…"))
        executor.execute {
            val res = dockerService.listComposeProjects(server)
            mainHandler.post {
                if (activeSubTab != DockerSubTab.COMPOSE) return@post
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        composeProjects = res.data
                        adapter.notifyDataSetChanged()
                        if (composeProjects.isEmpty()) {
                            listView.visibility = View.GONE
                            stateHost.addView(
                                UiKit.makeEmptyState(
                                    ctx,
                                    "Tidak Ada Project Compose",
                                    "Tidak ditemukan project Docker Compose aktif atau terdaftar di ${server.name}.",
                                    "Muat Ulang"
                                ) { loadComposeProjects() }
                            )
                        } else {
                            listView.visibility = View.VISIBLE
                        }
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                res.error,
                                onRetry = { loadComposeProjects() },
                                onTrustHostKey = { m -> onTrustHostKey(m) { loadComposeProjects() } }
                            )
                        )
                    }
                }
            }
        }
    }

    private fun renderComposeCard(p: DockerComposeProject): View {
        val card = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, p.name, 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
            }
        )
        top.addView(UiKit.makeBadge(ctx, p.status, UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN))
        card.addView(top)

        if (p.configFiles.isNotBlank()) {
            card.addView(
                UiKit.makeText(ctx, "Config: ${p.configFiles}", 11.5f, UiKit.COLOR_TEXT_SECONDARY, mono = true).apply {
                    setPadding(0, UiKit.dp(ctx, 4), 0, 0)
                }
            )
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 10), 0, 0)
        }
        btnRow.addView(
            UiKit.makeButton(ctx, "Up (-d)", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                confirmComposeAction(p, ComposeAction.UP)
            }
        )
        UiKit.addSpacer(btnRow, ctx, widthDp = 6)
        btnRow.addView(
            UiKit.makeButton(ctx, "Restart", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
                confirmComposeAction(p, ComposeAction.RESTART)
            }
        )
        UiKit.addSpacer(btnRow, ctx, widthDp = 6)
        btnRow.addView(
            UiKit.makeButton(ctx, "Down", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                confirmComposeAction(p, ComposeAction.DOWN)
            }
        )
        card.addView(btnRow)
        return card
    }

    private fun confirmComposeAction(project: DockerComposeProject, action: ComposeAction) {
        val cmdPreview = DockerService.buildComposeActionCommand(project, action)
        AlertDialog.Builder(ctx)
            .setTitle("Konfirmasi Compose ${action.label}")
            .setMessage(
                "Jalankan '${action.label}' untuk project Compose '${project.name}'?\n\nPerintah:\n$cmdPreview"
            )
            .setNegativeButton("Batal", null)
            .setPositiveButton(action.label) { _, _ ->
                executeComposeAction(project, action)
            }
            .show()
    }

    private fun executeComposeAction(project: DockerComposeProject, action: ComposeAction) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Menjalankan compose ${action.commandWord} pada '${project.name}'…"))
        executor.execute {
            val res = dockerService.performComposeAction(server, project, action)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Compose ${action.label} '${project.name}' selesai", Toast.LENGTH_LONG).show()
                        loadComposeProjects()
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeComposeAction(project, action) })
                    }
                }
            }
        }
    }

    // ==================== FORMULAS (PREMIUM 1-TAP) ====================

    private fun renderFormulaCard(f: DockerFormula): View {
        val card = UiKit.makeCard(ctx, 12)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, f.name, 15f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
            }
        )
        top.addView(UiKit.makeBadge(ctx, f.category, UiKit.COLOR_PURPLE_BG, UiKit.COLOR_PURPLE))
        card.addView(top)

        card.addView(
            UiKit.makeText(ctx, f.summary, 12.5f, UiKit.COLOR_TEXT_SECONDARY).apply {
                setPadding(0, UiKit.dp(ctx, 4), 0, 0)
            }
        )
        val detail = buildString {
            append("Image: ").append(f.image)
            if (f.defaultPorts.isNotEmpty()) append("\nPorts: ").append(f.defaultPorts.joinToString(", "))
            if (f.defaultEnv.isNotEmpty()) append("\nEnv  : ").append(f.defaultEnv.joinToString(", "))
        }
        card.addView(
            UiKit.makeText(ctx, detail, 11f, UiKit.COLOR_ACCENT, mono = true).apply {
                setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 8))
            }
        )

        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(
            UiKit.makeButton(ctx, "Deploy 1-Ketuk", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                confirmDeployFormula(f)
            }
        )
        UiKit.addSpacer(row, ctx, widthDp = 8)
        row.addView(
            UiKit.makeButton(ctx, "Ubah di Wizard", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                openCreationWizardDialog(
                    DockerCreateSpec(
                        image = f.image,
                        containerName = f.defaultName,
                        ports = f.defaultPorts,
                        envVars = f.defaultEnv
                    )
                )
            }
        )
        card.addView(row)
        return card
    }

    private fun confirmDeployFormula(f: DockerFormula) {
        val spec = DockerCreateSpec(
            image = f.image,
            containerName = f.defaultName,
            ports = f.defaultPorts,
            envVars = f.defaultEnv
        )
        val cmd = DockerService.buildCreateCommand(spec)
        AlertDialog.Builder(ctx)
            .setTitle("Deploy Formula: ${f.name}")
            .setMessage("${f.summary}\n\nPerintah yang akan dijalankan:\n$cmd")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Deploy Sekarang") { _, _ ->
                executeCreateContainer(spec)
            }
            .show()
    }

    // ==================== CREATION WIZARD (PREMIUM) ====================

    private fun openCreationWizardDialog(prefill: DockerCreateSpec?) {
        val server = prefs.getSelectedServer() ?: return
        var step = 0 // 0=Image, 1=Nama, 2=Port, 3=Env, 4=Review

        val imageInput = UiKit.makeInput(ctx, "Contoh: nginx:alpine", prefill?.image ?: "")
        val nameInput = UiKit.makeInput(ctx, "Contoh: web-prod (opsional)", prefill?.containerName ?: "")
        val restartInput = UiKit.makeInput(ctx, "unless-stopped / always / no", prefill?.restartPolicy ?: "unless-stopped")
        val portsInput = UiKit.makeInput(
            ctx,
            "Satu port per baris, mis.\n8080:80\n8443:443",
            prefill?.ports?.joinToString("\n") ?: "",
            singleLine = false
        ).apply { minLines = 3 }
        val envInput = UiKit.makeInput(
            ctx,
            "Satu KEY=VALUE per baris, mis.\nNODE_ENV=production\nTZ=Asia/Jakarta",
            prefill?.envVars?.joinToString("\n") ?: "",
            singleLine = false
        ).apply { minLines = 3 }

        val stepTitle = UiKit.makeText(ctx, "", 14f, UiKit.COLOR_ACCENT, bold = true)
        val stepBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val reviewPreview = UiKit.makeText(ctx, "", 12f, UiKit.COLOR_TEXT_PRIMARY, mono = true).apply {
            background = UiKit.roundedBg(ctx, UiKit.COLOR_CONSOLE_BG, 8, UiKit.COLOR_BORDER, 1)
            val p = UiKit.dp(ctx, 10)
            setPadding(p, p, p, p)
        }

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(stepTitle, UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx))
            addView(stepBody, UiKit.lpMatchWrap())
        }

        fun currentSpec(): DockerCreateSpec = DockerCreateSpec(
            image = imageInput.text.toString().trim(),
            containerName = nameInput.text.toString().trim(),
            ports = portsInput.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() },
            envVars = envInput.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() },
            restartPolicy = restartInput.text.toString().trim().ifBlank { "unless-stopped" }
        )

        var dialogRef: AlertDialog? = null

        fun renderStep() {
            stepBody.removeAllViews()
            (imageInput.parent as? ViewGroup)?.removeView(imageInput)
            (nameInput.parent as? ViewGroup)?.removeView(nameInput)
            (restartInput.parent as? ViewGroup)?.removeView(restartInput)
            (portsInput.parent as? ViewGroup)?.removeView(portsInput)
            (envInput.parent as? ViewGroup)?.removeView(envInput)
            (reviewPreview.parent as? ViewGroup)?.removeView(reviewPreview)

            when (step) {
                0 -> {
                    stepTitle.text = "Langkah 1/5 — Image Docker"
                    stepBody.addView(UiKit.makeText(ctx, "Masukkan nama image (repository:tag) yang akan dijalankan:", 12.5f, UiKit.COLOR_TEXT_SECONDARY))
                    UiKit.addSpacer(stepBody, ctx, heightDp = 6)
                    stepBody.addView(imageInput, UiKit.lpMatchWrap())
                }
                1 -> {
                    stepTitle.text = "Langkah 2/5 — Nama Container & Restart Policy"
                    stepBody.addView(UiKit.makeText(ctx, "Nama container (opsional):", 12f, UiKit.COLOR_TEXT_SECONDARY))
                    UiKit.addSpacer(stepBody, ctx, heightDp = 4)
                    stepBody.addView(nameInput, UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx))
                    stepBody.addView(UiKit.makeText(ctx, "Restart policy (unless-stopped / always / no):", 12f, UiKit.COLOR_TEXT_SECONDARY))
                    UiKit.addSpacer(stepBody, ctx, heightDp = 4)
                    stepBody.addView(restartInput, UiKit.lpMatchWrap())
                }
                2 -> {
                    stepTitle.text = "Langkah 3/5 — Port Mapping (opsional)"
                    stepBody.addView(UiKit.makeText(ctx, "Format host:container (satu per baris):", 12.5f, UiKit.COLOR_TEXT_SECONDARY))
                    UiKit.addSpacer(stepBody, ctx, heightDp = 6)
                    stepBody.addView(portsInput, UiKit.lpMatchWrap())
                }
                3 -> {
                    stepTitle.text = "Langkah 4/5 — Environment Variables (opsional)"
                    stepBody.addView(UiKit.makeText(ctx, "Format KEY=VALUE (satu per baris):", 12.5f, UiKit.COLOR_TEXT_SECONDARY))
                    UiKit.addSpacer(stepBody, ctx, heightDp = 6)
                    stepBody.addView(envInput, UiKit.lpMatchWrap())
                }
                4 -> {
                    stepTitle.text = "Langkah 5/5 — Review & Create"
                    val spec = currentSpec()
                    val previewText = try {
                        val cmd = DockerService.buildCreateCommand(spec)
                        "Server: ${server.name}\nImage : ${spec.image}\nNama  : ${spec.containerName.ifBlank { "(otomatis)" }}\nPorts : ${spec.ports.ifEmpty { listOf("-") }.joinToString(", ")}\nEnv   : ${spec.envVars.size} variabel\n\nPerintah final:\n$cmd"
                    } catch (e: Exception) {
                        "Validasi gagal: ${e.message}"
                    }
                    reviewPreview.text = previewText
                    stepBody.addView(reviewPreview, UiKit.lpMatchWrap())
                }
            }

            dialogRef?.let { dlg ->
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).visibility = if (step > 0) View.VISIBLE else View.GONE
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).text = if (step == 4) "Create Container" else "Lanjut →"
            }
        }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Container Creation Wizard")
            .setView(ScrollView(ctx).apply { addView(container) })
            .setNegativeButton("Batal", null)
            .setNeutralButton("← Kembali", null)
            .setPositiveButton("Lanjut →", null)
            .create()
        dialogRef = dialog

        dialog.setOnShowListener {
            renderStep()
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if (step > 0) {
                    step--
                    renderStep()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (step == 0 && imageInput.text.toString().trim().isEmpty()) {
                    imageInput.error = "Nama image wajib diisi"
                    return@setOnClickListener
                }
                if (step < 4) {
                    step++
                    renderStep()
                } else {
                    val spec = currentSpec()
                    try {
                        DockerService.buildCreateCommand(spec)
                    } catch (e: IllegalArgumentException) {
                        Toast.makeText(ctx, e.message ?: "Input tidak valid", Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    executeCreateContainer(spec)
                }
            }
        }
        dialog.show()
    }

    private fun executeCreateContainer(spec: DockerCreateSpec) {
        val server = prefs.getSelectedServer() ?: return
        activeSubTab = DockerSubTab.CONTAINERS
        rebuildSubTabChips()
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Membuat container dari image '${spec.image}'…"))
        executor.execute {
            val res = dockerService.createContainer(server, spec)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Container berhasil dibuat!", Toast.LENGTH_LONG).show()
                        loadContainers(force = true)
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeCreateContainer(spec) })
                    }
                }
            }
        }
    }

    companion object {
        private const val STATS_POLL_INTERVAL_MS = 3_500L
    }
}
