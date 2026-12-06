package id.sshku.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import id.sshku.app.data.AppPreferences
import id.sshku.app.model.HostKeyMismatch
import id.sshku.app.model.SftpEntry
import id.sshku.app.model.SftpSortBy
import id.sshku.app.model.SftpTransferJob
import id.sshku.app.model.SshResult
import id.sshku.app.model.Tier
import id.sshku.app.model.TransferState
import id.sshku.app.service.SftpService
import id.sshku.app.service.SftpTransferManager
import id.sshku.app.tier.FeatureGate
import id.sshku.app.tier.TierPolicy
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService

class SftpTabView(
    private val ctx: Context,
    private val prefs: AppPreferences,
    private val sftpService: SftpService,
    private val transferManager: SftpTransferManager,
    private val executor: ExecutorService,
    private val mainHandler: Handler,
    private val onNavigateToServers: () -> Unit,
    private val onOpenPaywall: (Tier) -> Unit,
    private val onServerSwitched: () -> Unit,
    private val onRequestFilePicker: () -> Unit,
    private val onTrustHostKey: (HostKeyMismatch, () -> Unit) -> Unit
) {
    val root: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 8))
    }

    private val subtitle = UiKit.makeText(ctx, "", 12f, UiKit.COLOR_TEXT_SECONDARY, mono = true)
    private val teaserBannerHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val breadcrumbRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val breadcrumbScroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        background = UiKit.roundedBg(ctx, UiKit.COLOR_CONSOLE_BG, 8, UiKit.COLOR_BORDER, 1)
        val p = UiKit.dp(ctx, 6)
        setPadding(p, p, p, p)
        addView(breadcrumbRow)
    }
    private val toolbarRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val toolbarScroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(toolbarRow)
    }
    private val filterRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val filterInput = UiKit.makeInput(ctx, "Cari berkas di folder ini…")
    private val bulkBar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = UiKit.roundedBg(ctx, UiKit.COLOR_SURFACE_ALT, 8, UiKit.COLOR_ACCENT, 1)
        val p = UiKit.dp(ctx, 8)
        setPadding(p, p, p, p)
        visibility = View.GONE
    }
    private val stateHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val listView = ListView(ctx).apply {
        divider = null
        dividerHeight = UiKit.dp(ctx, 8)
        isFastScrollEnabled = true
    }
    private val gridView = GridView(ctx).apply {
        numColumns = 2
        horizontalSpacing = UiKit.dp(ctx, 8)
        verticalSpacing = UiKit.dp(ctx, 8)
        visibility = View.GONE
    }

    private var loadedServerId: String? = null
    private var basePath: String? = null
    private var currentPath: String? = null
    private var rawEntries: List<SftpEntry> = emptyList()
    private var visibleEntries: List<SftpEntry> = emptyList()
    private var busy = false

    // View & filter options
    private var showHidden = false
    private var isGridView = false
    private var sortBy = SftpSortBy.NAME
    private var sortAsc = true

    // Bulk selection state
    private var bulkMode = false
    private val selectedPaths = LinkedHashSet<String>()

    // Live queue dialog refresh hook
    private var queueDialogRefresh: (() -> Unit)? = null
    private var queueBadgeBtn: TextView? = null

    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = visibleEntries.size
        override fun getItem(position: Int): SftpEntry = visibleEntries[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val item = visibleEntries[position]
            val selected = selectedPaths.contains(item.fullPath)
            return if (isGridView) renderGridCard(item, selected) else renderListCard(item, selected)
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
            addView(UiKit.makeText(ctx, "SFTP Browser", 17f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
            addView(subtitle)
        }
        header.addView(titleCol)

        val qBtn = UiKit.makeButton(ctx, "Antrean (0)", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
            if (!TierPolicy.canUseSftpFileActions(prefs.getTier())) {
                onOpenPaywall(Tier.PRO)
            } else {
                showTransferQueueDialog()
            }
        }
        queueBadgeBtn = qBtn
        header.addView(qBtn)
        UiKit.addSpacer(header, ctx, widthDp = 6)
        header.addView(
            UiKit.makeButton(ctx, "Muat Ulang", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = true) {
                loadDirectory(currentPath)
            }
        )
        root.addView(header)

        root.addView(teaserBannerHost, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))
        root.addView(breadcrumbScroll, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))
        root.addView(toolbarScroll, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))

        filterInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyViewFilters()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        filterRow.addView(filterInput, UiKit.lpWeight(1f, horizontal = true))
        root.addView(filterRow, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))
        root.addView(bulkBar, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))
        root.addView(stateHost, UiKit.lpMatchWrap())

        listView.adapter = adapter
        gridView.adapter = adapter
        root.addView(listView, UiKit.lpWeight(1f))
        root.addView(gridView, UiKit.lpWeight(1f))

        transferManager.addListener {
            updateQueueBadge()
            queueDialogRefresh?.invoke()
        }
        updateQueueBadge()
    }

    private fun updateQueueBadge() {
        val active = transferManager.activeCount()
        val total = transferManager.getJobs().size
        queueBadgeBtn?.text = SftpUiState.formatQueueBadge(active, total)
    }

    fun onTabVisible(forceReload: Boolean = false) {
        val servers = prefs.getServers()
        val server = prefs.getSelectedServer()
        val tier = prefs.getTier()

        teaserBannerHost.removeAllViews()
        stateHost.removeAllViews()

        if (server == null) {
            subtitle.text = "Belum ada server aktif"
            setBrowserVisible(false)
            stateHost.addView(
                UiKit.makeEmptyState(
                    ctx,
                    "Belum Ada Server",
                    "Tambahkan server SSH terlebih dahulu untuk menjelajah berkas lewat SFTP.",
                    "Buka Daftar Server"
                ) { onNavigateToServers() }
            )
            return
        }

        subtitle.text = "${server.name} (${server.displayEndpoint()})"
        val serverIndex = prefs.getServerIndex(server.id)

        if (!TierPolicy.canBrowseSftpServer(tier, serverIndex)) {
            setBrowserVisible(false)
            val firstServer = servers.firstOrNull()
            val lockCard = UiKit.makeTierLockCard(ctx, FeatureGate.SFTP_FULL, tier, onOpenPaywall)
            if (firstServer != null) {
                UiKit.addSpacer(lockCard, ctx, heightDp = 8)
                lockCard.addView(
                    UiKit.makeButton(ctx, "Beralih ke Server #1 (${firstServer.name}) untuk Teaser", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                        prefs.setSelectedServerId(firstServer.id)
                        loadedServerId = null
                        basePath = null
                        currentPath = null
                        onServerSwitched()
                        onTabVisible(forceReload = true)
                    }
                )
            }
            stateHost.addView(lockCard)
            return
        }

        setBrowserVisible(true)
        rebuildToolbar()

        if (loadedServerId != server.id) {
            basePath = null
            currentPath = null
            loadedServerId = server.id
            bulkMode = false
            selectedPaths.clear()
            updateBulkBar()
            loadDirectory(null)
        } else {
            val bp = basePath
            val cp = currentPath
            if (bp != null && cp != null && !TierPolicy.canEnterSftpPath(tier, bp, cp)) {
                currentPath = bp
                loadDirectory(bp)
            } else if (forceReload || currentPath == null) {
                loadDirectory(currentPath)
            } else {
                renderTeaserBanner()
                renderBreadcrumbs()
                applyViewFilters()
            }
        }
    }

    private fun setBrowserVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        breadcrumbScroll.visibility = v
        toolbarScroll.visibility = v
        filterRow.visibility = v
        if (!visible) {
            bulkBar.visibility = View.GONE
            listView.visibility = View.GONE
            gridView.visibility = View.GONE
        } else {
            syncListOrGridVisibility()
        }
    }

    private fun syncListOrGridVisibility() {
        if (visibleEntries.isEmpty()) {
            listView.visibility = View.GONE
            gridView.visibility = View.GONE
        } else {
            listView.visibility = if (isGridView) View.GONE else View.VISIBLE
            gridView.visibility = if (isGridView) View.VISIBLE else View.GONE
        }
    }

    private fun renderTeaserBanner() {
        teaserBannerHost.removeAllViews()
        val tier = prefs.getTier()
        if (tier != Tier.FREE) return

        val depth = if (basePath != null && currentPath != null) {
            TierPolicy.relativeDepthFromBase(basePath!!, currentPath!!) ?: 0
        } else 0

        val banner = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundedBg(ctx, 0xFF2B2110.toInt(), 10, UiKit.COLOR_AMBER, 1)
            val p = UiKit.dp(ctx, 10)
            setPadding(p, p, p, p)
        }
        banner.addView(
            UiKit.makeText(
                ctx,
                "Mode Free (Teaser): Server #1 • Level $depth/${TierPolicy.FREE_SFTP_MAX_DEPTH} • Aksi berkas terkunci",
                11.5f,
                UiKit.COLOR_AMBER,
                bold = true
            ).apply { layoutParams = UiKit.lpWeight(1f, horizontal = true) }
        )
        UiKit.addSpacer(banner, ctx, widthDp = 8)
        banner.addView(
            UiKit.makeButton(ctx, "Upgrade Pro", UiKit.COLOR_AMBER_BG, Color.WHITE, small = true) {
                onOpenPaywall(Tier.PRO)
            }
        )
        teaserBannerHost.addView(banner)
    }

    private fun rebuildToolbar() {
        toolbarRow.removeAllViews()
        val canWrite = TierPolicy.canUseSftpFileActions(prefs.getTier())

        fun addBtn(label: String, bg: Int, fg: Int, onClick: () -> Unit) {
            toolbarRow.addView(UiKit.makeButton(ctx, label, bg, fg, small = true, onClick = onClick))
            UiKit.addSpacer(toolbarRow, ctx, widthDp = 6)
        }

        addBtn("Naik", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY) {
            val cp = currentPath ?: return@addBtn
            navigateTo(SftpService.parentPath(cp))
        }
        addBtn("Home", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY) {
            val bp = basePath
            if (bp != null) navigateTo(bp) else loadDirectory(null)
        }
        addBtn(
            if (canWrite) "Upload" else "Upload [Pro]",
            if (canWrite) UiKit.COLOR_ACCENT_DARK else UiKit.COLOR_SURFACE_ALT,
            if (canWrite) Color.WHITE else UiKit.COLOR_AMBER
        ) {
            if (!canWrite) showProLockDialog("Unggah berkas (Upload)") else onRequestFilePicker()
        }
        addBtn(
            if (canWrite) "+ Folder" else "+ Folder [Pro]",
            if (canWrite) UiKit.COLOR_GREEN_BG else UiKit.COLOR_SURFACE_ALT,
            if (canWrite) UiKit.COLOR_GREEN else UiKit.COLOR_AMBER
        ) {
            if (!canWrite) showProLockDialog("Buat folder (mkdir)") else showMkdirDialog()
        }
        addBtn(
            if (bulkMode) "Selesai Pilih" else "Pilih Banyak",
            if (bulkMode) UiKit.COLOR_ACCENT_DARK else UiKit.COLOR_SURFACE_ALT,
            Color.WHITE
        ) {
            if (!canWrite) {
                showProLockDialog("Bulk select & bulk download")
            } else {
                bulkMode = !bulkMode
                if (!bulkMode) selectedPaths.clear()
                updateBulkBar()
                rebuildToolbar()
                adapter.notifyDataSetChanged()
            }
        }
        addBtn("Bookmark", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_AMBER) {
            showBookmarksDialog()
        }
        addBtn("Disk", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT) {
            showDiskUsageDialog()
        }
        addBtn("Urut: ${sortBy.label}", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY) {
            showSortDialog()
        }
        addBtn(if (isGridView) "List" else "Grid", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY) {
            isGridView = !isGridView
            rebuildToolbar()
            syncListOrGridVisibility()
            adapter.notifyDataSetChanged()
        }
        addBtn(
            if (showHidden) ".Dot: ON" else ".Dot: OFF",
            if (showHidden) UiKit.COLOR_GREEN_BG else UiKit.COLOR_SURFACE_ALT,
            if (showHidden) UiKit.COLOR_GREEN else UiKit.COLOR_TEXT_SECONDARY
        ) {
            showHidden = !showHidden
            rebuildToolbar()
            applyViewFilters()
        }
    }

    private fun updateBulkBar() {
        bulkBar.removeAllViews()
        if (!bulkMode) {
            bulkBar.visibility = View.GONE
            return
        }
        bulkBar.visibility = View.VISIBLE
        val fileEntries = visibleEntries.filter { !it.isDirectory }
        bulkBar.addView(
            UiKit.makeText(ctx, "${selectedPaths.size} berkas dipilih", 12f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
            }
        )
        bulkBar.addView(
            UiKit.makeButton(ctx, "Semua", UiKit.COLOR_SURFACE, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                if (selectedPaths.size == fileEntries.size && fileEntries.isNotEmpty()) {
                    selectedPaths.clear()
                } else {
                    selectedPaths.clear()
                    fileEntries.forEach { selectedPaths.add(it.fullPath) }
                }
                updateBulkBar()
                adapter.notifyDataSetChanged()
            }
        )
        UiKit.addSpacer(bulkBar, ctx, widthDp = 6)
        bulkBar.addView(
            UiKit.makeButton(ctx, "Unduh (${selectedPaths.size})", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = true) {
                startBulkDownload()
            }
        )
    }

    private fun startBulkDownload() {
        val server = prefs.getSelectedServer() ?: return
        val targets = visibleEntries.filter { !it.isDirectory && selectedPaths.contains(it.fullPath) }
        if (targets.isEmpty()) {
            Toast.makeText(ctx, "Pilih minimal satu berkas untuk diunduh", Toast.LENGTH_SHORT).show()
            return
        }
        val jobs = transferManager.enqueueBulkDownloads(server.id, server.name, targets, getAppDownloadDir())
        Toast.makeText(ctx, "${jobs.size} berkas ditambahkan ke antrean unduhan", Toast.LENGTH_LONG).show()
        bulkMode = false
        selectedPaths.clear()
        updateBulkBar()
        rebuildToolbar()
        adapter.notifyDataSetChanged()
        showTransferQueueDialog()
    }

    private fun renderListCard(item: SftpEntry, selected: Boolean): View {
        val card = UiKit.makeCard(ctx, 10).apply {
            if (selected) {
                background = UiKit.roundedBg(ctx, UiKit.COLOR_SURFACE, 12, UiKit.COLOR_ACCENT, 2)
            }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        if (bulkMode && !item.isDirectory) {
            val cb = CheckBox(ctx).apply {
                isChecked = selected
                setOnClickListener {
                    toggleSelection(item)
                }
            }
            row.addView(cb)
        }

        val iconLabel = when {
            item.isDirectory -> "[DIR]"
            item.isSymlink -> "[LNK]"
            else -> "[FILE]"
        }
        val iconColor = when {
            item.isDirectory -> UiKit.COLOR_AMBER
            item.isSymlink -> UiKit.COLOR_ACCENT
            else -> UiKit.COLOR_TEXT_SECONDARY
        }
        row.addView(
            UiKit.makeText(ctx, iconLabel, 11f, iconColor, bold = true, mono = true).apply {
                setPadding(0, 0, UiKit.dp(ctx, 8), 0)
            }
        )

        val infoCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = UiKit.lpWeight(1f, horizontal = true)
        }
        infoCol.addView(
            UiKit.makeText(ctx, item.name, 14f, UiKit.COLOR_TEXT_PRIMARY, bold = item.isDirectory).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        )
        val meta = if (item.isDirectory) {
            "Folder • ${item.permissionsString} (${item.octalPermissions})"
        } else {
            "${SftpService.formatFileSize(item.sizeBytes)} • ${item.permissionsString} (${item.octalPermissions})"
        }
        infoCol.addView(
            UiKit.makeText(ctx, meta, 11f, UiKit.COLOR_TEXT_SECONDARY, mono = true).apply {
                setPadding(0, UiKit.dp(ctx, 2), 0, 0)
            }
        )
        row.addView(infoCol)

        if (!bulkMode) {
            row.addView(
                UiKit.makeButton(ctx, "Aksi", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                    showEntryActionsDialog(item)
                }
            )
        }
        card.addView(row)

        card.setOnClickListener {
            if (bulkMode && !item.isDirectory) {
                toggleSelection(item)
            } else if (item.isDirectory) {
                navigateTo(item.fullPath)
            } else {
                showEntryActionsDialog(item)
            }
        }
        return card
    }

    private fun renderGridCard(item: SftpEntry, selected: Boolean): View {
        val card = UiKit.makeCard(ctx, 10).apply {
            if (selected) {
                background = UiKit.roundedBg(ctx, UiKit.COLOR_SURFACE, 12, UiKit.COLOR_ACCENT, 2)
            }
        }
        val iconLabel = when {
            item.isDirectory -> "[DIR]"
            item.isSymlink -> "[LNK]"
            else -> "[FILE]"
        }
        val iconColor = when {
            item.isDirectory -> UiKit.COLOR_AMBER
            item.isSymlink -> UiKit.COLOR_ACCENT
            else -> UiKit.COLOR_ACCENT
        }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(UiKit.makeText(ctx, iconLabel, 11f, iconColor, bold = true, mono = true).apply {
            layoutParams = UiKit.lpWeight(1f, horizontal = true)
        })
        if (bulkMode && !item.isDirectory) {
            top.addView(UiKit.makeBadge(ctx, if (selected) "✓" else "○", if (selected) UiKit.COLOR_ACCENT_DARK else UiKit.COLOR_SURFACE_ALT, Color.WHITE))
        }
        card.addView(top)

        card.addView(
            UiKit.makeText(ctx, item.name, 13f, UiKit.COLOR_TEXT_PRIMARY, bold = item.isDirectory).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 4))
            }
        )
        val sub = if (item.isDirectory) item.octalPermissions else "${SftpService.formatFileSize(item.sizeBytes)} • ${item.octalPermissions}"
        card.addView(UiKit.makeText(ctx, sub, 10.5f, UiKit.COLOR_TEXT_SECONDARY, mono = true))

        card.setOnClickListener {
            if (bulkMode && !item.isDirectory) {
                toggleSelection(item)
            } else if (item.isDirectory) {
                navigateTo(item.fullPath)
            } else {
                showEntryActionsDialog(item)
            }
        }
        return card
    }

    private fun toggleSelection(item: SftpEntry) {
        if (selectedPaths.contains(item.fullPath)) {
            selectedPaths.remove(item.fullPath)
        } else {
            selectedPaths.add(item.fullPath)
        }
        updateBulkBar()
        adapter.notifyDataSetChanged()
    }

    private fun applyViewFilters() {
        visibleEntries = SftpService.filterAndSortEntries(
            entries = rawEntries,
            query = filterInput.text.toString(),
            showHidden = showHidden,
            sortBy = sortBy,
            ascending = sortAsc
        )
        adapter.notifyDataSetChanged()
        syncListOrGridVisibility()
    }

    private fun renderBreadcrumbs() {
        breadcrumbRow.removeAllViews()
        val path = currentPath ?: return
        val crumbs = SftpService.breadcrumbs(path)
        for ((index, crumb) in crumbs.withIndex()) {
            if (index > 0) {
                breadcrumbRow.addView(UiKit.makeText(ctx, " / ", 12f, UiKit.COLOR_TEXT_SECONDARY, mono = true))
            }
            val isLast = index == crumbs.lastIndex
            breadcrumbRow.addView(
                UiKit.makeButton(
                    ctx,
                    crumb.label,
                    if (isLast) UiKit.COLOR_ACCENT_DARK else UiKit.COLOR_SURFACE_ALT,
                    Color.WHITE,
                    small = true
                ) {
                    if (!isLast) navigateTo(crumb.fullPath)
                }
            )
        }
        breadcrumbScroll.post { breadcrumbScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun navigateTo(targetPath: String) {
        val tier = prefs.getTier()
        val bp = basePath
        if (tier == Tier.FREE && bp != null && !TierPolicy.canEnterSftpPath(tier, bp, targetPath)) {
            val depth = TierPolicy.relativeDepthFromBase(bp, targetPath)
            val reason = if (depth == null) {
                "Mode Free SFTP (teaser) hanya mengizinkan penjelajahan mulai dari direktori awal ($bp) hingga kedalaman ${TierPolicy.FREE_SFTP_MAX_DEPTH} level."
            } else {
                "Batas kedalaman Mode Free SFTP tercapai (maksimal ${TierPolicy.FREE_SFTP_MAX_DEPTH} level dari $bp)."
            }
            AlertDialog.Builder(ctx)
                .setTitle("Batas Teaser SFTP (Tier Free)")
                .setMessage("$reason\n\nUpgrade ke Pro (${Tier.PRO.priceLabel}) untuk akses SFTP tanpa batas.")
                .setNegativeButton("Tutup", null)
                .setPositiveButton("Upgrade Pro") { _, _ -> onOpenPaywall(Tier.PRO) }
                .show()
            return
        }
        loadDirectory(targetPath)
    }

    /**
     * Loads a directory while strictly preserving currentPath & visibleEntries if
     * permission denied, timeout, or connection lost occurs.
     */
    private fun loadDirectory(path: String?) {
        val server = prefs.getSelectedServer() ?: return
        if (busy) return
        busy = true
        val previousPath = currentPath
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Membuka ${path ?: "direktori awal"} di ${server.name}…"))

        executor.execute {
            val res = sftpService.listDirectory(server, path)
            mainHandler.post {
                busy = false
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        val listing = res.data
                        if (basePath == null) basePath = listing.path
                        currentPath = listing.path
                        rawEntries = listing.entries
                        selectedPaths.clear()
                        updateBulkBar()
                        applyViewFilters()
                        renderTeaserBanner()
                        renderBreadcrumbs()
                        if (visibleEntries.isEmpty()) {
                            stateHost.addView(
                                UiKit.makeEmptyState(
                                    ctx,
                                    if (rawEntries.isEmpty()) "Direktori Kosong" else "Tidak Ada Hasil Filter",
                                    if (rawEntries.isEmpty()) {
                                        "Tidak ada berkas atau subfolder di ${listing.path}."
                                    } else {
                                        "Semua berkas tersembunyi oleh filter atau pengaturan .dot."
                                    },
                                    "Muat Ulang"
                                ) { loadDirectory(currentPath) }
                            )
                        }
                    }
                    is SshResult.Failure -> {
                        // Preserve currentPath & previous directory entries!
                        currentPath = previousPath
                        renderTeaserBanner()
                        renderBreadcrumbs()
                        syncListOrGridVisibility()
                        val preservedNote = if (previousPath != null) {
                            res.error.copy(cause = "${res.error.cause} (Posisi tetap di: $previousPath)")
                        } else {
                            res.error
                        }
                        stateHost.addView(
                            UiKit.makeErrorCard(
                                ctx,
                                preservedNote,
                                onRetry = { loadDirectory(path) },
                                onTrustHostKey = { m -> onTrustHostKey(m) { loadDirectory(path) } }
                            )
                        )
                    }
                }
            }
        }
    }

    // ==================== ENTRY ACTIONS (EDIT, DOWNLOAD, CHMOD, COPY, MOVE, RENAME, DELETE) ====================

    private fun showEntryActionsDialog(entry: SftpEntry) {
        val tier = prefs.getTier()
        val canWrite = TierPolicy.canUseSftpFileActions(tier)
        val canEdit = TierPolicy.isSftpEditorAllowed(tier)

        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        if (entry.isDirectory) {
            items.add("Buka Folder")
            actions.add { navigateTo(entry.fullPath) }
        } else {
            items.add(if (canEdit) "Edit Teks (Syntax Highlight)" else "Edit Teks [Premium]")
            actions.add {
                if (!canEdit) onOpenPaywall(Tier.PREMIUM)
                else openTextEditor(entry)
            }
            items.add(if (canWrite) "Unduh (Antrean & Resume)" else "Unduh [Pro]")
            actions.add {
                if (!canWrite) showProLockDialog("Unduh berkas '${entry.name}'")
                else enqueueDownloadEntry(entry)
            }
        }

        items.add("Info Berkas")
        actions.add { showFileInfoDialog(entry) }

        items.add(if (canWrite) "Ubah Izin (chmod visual)" else "Ubah Izin (chmod) [Pro]")
        actions.add {
            if (!canWrite) showProLockDialog("Ubah izin (chmod)")
            else showChmodDialog(entry)
        }

        items.add(if (canWrite) "Salin ke Direktori Lain (Copy)" else "Salin (Copy) [Pro]")
        actions.add {
            if (!canWrite) showProLockDialog("Salin berkas/folder")
            else showCopyOrMoveDialog(entry, isMove = false)
        }

        items.add(if (canWrite) "Pindah ke Direktori Lain (Move)" else "Pindah (Move) [Pro]")
        actions.add {
            if (!canWrite) showProLockDialog("Pindah berkas/folder")
            else showCopyOrMoveDialog(entry, isMove = true)
        }

        items.add(if (canWrite) "Ubah Nama (Rename)" else "Ubah Nama [Pro]")
        actions.add {
            if (!canWrite) showProLockDialog("Ubah nama '${entry.name}'")
            else showRenameDialog(entry)
        }

        items.add(if (canWrite) "Hapus" else "Hapus [Pro]")
        actions.add {
            if (!canWrite) showProLockDialog("Hapus '${entry.name}'")
            else confirmDeleteEntry(entry)
        }

        AlertDialog.Builder(ctx)
            .setTitle(entry.name)
            .setItems(items.toTypedArray()) { _, which -> actions[which].invoke() }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun openTextEditor(entry: SftpEntry) {
        val server = prefs.getSelectedServer() ?: return
        SftpTextEditorDialog.open(
            ctx = ctx,
            server = server,
            entry = entry,
            sftpService = sftpService,
            executor = executor,
            mainHandler = mainHandler,
            onSaved = { loadDirectory(currentPath) }
        )
    }

    private fun enqueueDownloadEntry(entry: SftpEntry) {
        val server = prefs.getSelectedServer() ?: return
        transferManager.enqueueDownload(server.id, server.name, entry, getAppDownloadDir())
        Toast.makeText(ctx, "'${entry.name}' ditambahkan ke antrean unduhan", Toast.LENGTH_SHORT).show()
        showTransferQueueDialog()
    }

    // ==================== VISUAL CHMOD DIALOG ====================

    private fun showChmodDialog(entry: SftpEntry) {
        val initialMode = SftpService.parseOctalMode(entry.octalPermissions) ?: 0x1A4 // 0644
        var mode = initialMode and 0x1FF

        val rootBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
        }
        val preview = UiKit.makeText(ctx, "", 15f, UiKit.COLOR_ACCENT, bold = true, mono = true)
        rootBox.addView(UiKit.makeText(ctx, entry.fullPath, 11.5f, UiKit.COLOR_TEXT_SECONDARY, mono = true))
        UiKit.addSpacer(rootBox, ctx, heightDp = 6)
        rootBox.addView(preview)
        UiKit.addSpacer(rootBox, ctx, heightDp = 10)

        fun updatePreview() {
            preview.text = "Oktal: ${SftpService.modeToOctalString(mode)}   Simbolik: ${SftpService.modeToSymbolic(mode)}"
        }

        val groups = listOf(
            "Owner (Pemilik)" to intArrayOf(0x100, 0x080, 0x040),
            "Group (Grup)" to intArrayOf(0x020, 0x010, 0x008),
            "Others (Lainnya)" to intArrayOf(0x004, 0x002, 0x001)
        )
        val permLabels = arrayOf("Read (4)", "Write (2)", "Exec (1)")

        for ((groupLabel, bits) in groups) {
            rootBox.addView(UiKit.makeText(ctx, groupLabel, 12.5f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0..2) {
                val bit = bits[i]
                val cb = CheckBox(ctx).apply {
                    text = permLabels[i]
                    setTextColor(UiKit.COLOR_TEXT_SECONDARY)
                    isChecked = (mode and bit) != 0
                    setOnCheckedChangeListener { _, checked ->
                        mode = if (checked) (mode or bit) else (mode and bit.inv())
                        updatePreview()
                    }
                }
                row.addView(cb, UiKit.lpWeight(1f, horizontal = true))
            }
            rootBox.addView(row, UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx))
        }
        updatePreview()

        AlertDialog.Builder(ctx)
            .setTitle("Ubah Izin (chmod): ${entry.name}")
            .setView(ScrollView(ctx).apply { addView(rootBox) })
            .setNegativeButton("Batal", null)
            .setPositiveButton("Terapkan") { _, _ ->
                val targetMode = mode
                val octal = SftpService.modeToOctalString(targetMode)
                AlertDialog.Builder(ctx)
                    .setTitle("Konfirmasi chmod")
                    .setMessage("Ubah izin '${entry.name}' menjadi $octal (${SftpService.modeToSymbolic(targetMode)})?")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Terapkan") { _, _ ->
                        executeChmod(entry, targetMode, octal)
                    }
                    .show()
            }
            .show()
    }

    private fun executeChmod(entry: SftpEntry, mode: Int, octal: String) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Mengubah izin '${entry.name}' ke $octal…"))
        executor.execute {
            val res = sftpService.chmod(server, entry.fullPath, mode)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Izin '${entry.name}' diubah ke $octal", Toast.LENGTH_SHORT).show()
                        loadDirectory(currentPath)
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeChmod(entry, mode, octal) })
                    }
                }
            }
        }
    }

    // ==================== COPY / MOVE ====================

    private fun showCopyOrMoveDialog(entry: SftpEntry, isMove: Boolean) {
        val server = prefs.getSelectedServer() ?: return
        val verb = if (isMove) "Pindah (Move)" else "Salin (Copy)"
        val destInput = UiKit.makeInput(ctx, "/path/direktori/tujuan", currentPath ?: "/")
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Sumber: ${entry.fullPath}", 11.5f, UiKit.COLOR_TEXT_SECONDARY, mono = true))
            UiKit.addSpacer(this, ctx, heightDp = 8)
            addView(UiKit.makeText(ctx, "Direktori tujuan:", 12.5f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
            UiKit.addSpacer(this, ctx, heightDp = 4)
            addView(destInput, UiKit.lpMatchWrap())

            val bms = prefs.getBookmarks(server.id)
            if (bms.isNotEmpty()) {
                UiKit.addSpacer(this, ctx, heightDp = 8)
                addView(UiKit.makeText(ctx, "Pilih cepat dari Bookmark:", 11.5f, UiKit.COLOR_TEXT_SECONDARY))
                val bmRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                for (bm in bms) {
                    bmRow.addView(
                        UiKit.makeButton(ctx, bm.label, UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_AMBER, small = true) {
                            destInput.setText(bm.path)
                        }
                    )
                    UiKit.addSpacer(bmRow, ctx, widthDp = 6)
                }
                addView(HorizontalScrollView(ctx).apply { addView(bmRow) })
            }
        }

        AlertDialog.Builder(ctx)
            .setTitle("$verb: ${entry.name}")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Lanjut") { _, _ ->
                val destDir = destInput.text.toString().trim()
                if (destDir.isEmpty()) {
                    Toast.makeText(ctx, "Direktori tujuan wajib diisi", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                AlertDialog.Builder(ctx)
                    .setTitle("Konfirmasi $verb")
                    .setMessage("$verb '${entry.name}' ke:\n$destDir ?")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Konfirmasi") { _, _ ->
                        executeCopyOrMove(entry, destDir, isMove)
                    }
                    .show()
            }
            .show()
    }

    private fun executeCopyOrMove(entry: SftpEntry, destDir: String, isMove: Boolean) {
        val server = prefs.getSelectedServer() ?: return
        val label = if (isMove) "Memindahkan" else "Menyalin"
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "$label '${entry.name}' ke $destDir…"))
        executor.execute {
            val res = if (isMove) {
                sftpService.moveEntry(server, entry, destDir)
            } else {
                sftpService.copyEntry(server, entry, destDir)
            }
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Berhasil: ${res.data}", Toast.LENGTH_LONG).show()
                        loadDirectory(currentPath)
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeCopyOrMove(entry, destDir, isMove) })
                    }
                }
            }
        }
    }

    // ==================== BOOKMARKS PER SERVER ====================

    private fun showBookmarksDialog() {
        val server = prefs.getSelectedServer() ?: return
        val cp = currentPath ?: "/"
        val bms = prefs.getBookmarks(server.id)

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 14)
            setPadding(p, p, p, p)
        }
        var dialogRef: AlertDialog? = null

        container.addView(
            UiKit.makeButton(ctx, "+ Simpan Direktori Ini ($cp)", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = true) {
                val nameInput = UiKit.makeInput(ctx, "Label bookmark", cp.substringAfterLast('/').ifBlank { "/" })
                AlertDialog.Builder(ctx)
                    .setTitle("Tambah Bookmark")
                    .setView(nameInput)
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Simpan") { _, _ ->
                        prefs.addBookmark(server.id, nameInput.text.toString(), cp)
                        Toast.makeText(ctx, "Bookmark disimpan", Toast.LENGTH_SHORT).show()
                        dialogRef?.dismiss()
                        showBookmarksDialog()
                    }
                    .show()
            },
            UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx)
        )

        if (bms.isEmpty()) {
            container.addView(
                UiKit.makeText(ctx, "Belum ada bookmark untuk server '${server.name}'.", 12.5f, UiKit.COLOR_TEXT_SECONDARY)
            )
        } else {
            for (bm in bms) {
                val row = UiKit.makeCard(ctx, 10)
                val top = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val col = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = UiKit.lpWeight(1f, horizontal = true)
                    addView(UiKit.makeText(ctx, bm.label, 14f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
                    addView(UiKit.makeText(ctx, bm.path, 11.5f, UiKit.COLOR_ACCENT, mono = true))
                }
                top.addView(col)
                top.addView(
                    UiKit.makeButton(ctx, "Buka", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                        dialogRef?.dismiss()
                        navigateTo(bm.path)
                    }
                )
                UiKit.addSpacer(top, ctx, widthDp = 6)
                top.addView(
                    UiKit.makeButton(ctx, "Hapus", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                        prefs.removeBookmark(server.id, bm.id)
                        dialogRef?.dismiss()
                        showBookmarksDialog()
                    }
                )
                row.addView(top)
                container.addView(row, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
            }
        }

        dialogRef = AlertDialog.Builder(ctx)
            .setTitle("Bookmark SFTP (${server.name})")
            .setView(ScrollView(ctx).apply { addView(container) })
            .setNegativeButton("Tutup", null)
            .create()
        dialogRef.show()
    }

    // ==================== DISK USAGE (STATVFS VIA DF) ====================

    private fun showDiskUsageDialog() {
        val server = prefs.getSelectedServer() ?: return
        val path = currentPath ?: "/"
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
        }
        val infoTv = UiKit.makeText(ctx, "Membaca penggunaan disk (df / statvfs) untuk $path…", 12.5f, UiKit.COLOR_TEXT_PRIMARY, mono = true)
        val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
        }
        box.addView(infoTv)
        UiKit.addSpacer(box, ctx, heightDp = 10)
        box.addView(bar, UiKit.lpMatchWrap())

        AlertDialog.Builder(ctx)
            .setTitle("Disk Usage: $path")
            .setView(box)
            .setNegativeButton("Tutup", null)
            .show()

        executor.execute {
            val res = sftpService.getDiskUsage(server, path)
            mainHandler.post {
                when (res) {
                    is SshResult.Success -> {
                        val d = res.data
                        bar.visibility = View.VISIBLE
                        bar.progress = d.usedPercent
                        infoTv.text = buildString {
                            append("Filesystem: ").append(d.filesystem).append('\n')
                            append("Mount     : ").append(d.mountPoint).append('\n')
                            append("Total     : ").append(SftpService.formatFileSize(d.totalBytes)).append('\n')
                            append("Terpakai  : ").append(SftpService.formatFileSize(d.usedBytes)).append(" (${d.usedPercent}%)\n")
                            append("Tersedia  : ").append(SftpService.formatFileSize(d.availableBytes))
                        }
                    }
                    is SshResult.Failure -> {
                        infoTv.text = "${res.error.title}\n${res.error.cause}\n${res.error.detail}"
                    }
                }
            }
        }
    }

    // ==================== SORT DIALOG ====================

    private fun showSortDialog() {
        val options = arrayOf(
            "Nama (A → Z)",
            "Nama (Z → A)",
            "Ukuran (Terkecil → Terbesar)",
            "Ukuran (Terbesar → Terkecil)",
            "Tanggal Diubah (Terbaru)",
            "Tanggal Diubah (Terlama)",
            "Tipe / Ekstensi (A → Z)"
        )
        AlertDialog.Builder(ctx)
            .setTitle("Urutkan Berkas")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> { sortBy = SftpSortBy.NAME; sortAsc = true }
                    1 -> { sortBy = SftpSortBy.NAME; sortAsc = false }
                    2 -> { sortBy = SftpSortBy.SIZE; sortAsc = true }
                    3 -> { sortBy = SftpSortBy.SIZE; sortAsc = false }
                    4 -> { sortBy = SftpSortBy.DATE; sortAsc = false }
                    5 -> { sortBy = SftpSortBy.DATE; sortAsc = true }
                    6 -> { sortBy = SftpSortBy.TYPE; sortAsc = true }
                }
                rebuildToolbar()
                applyViewFilters()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // ==================== TRANSFER QUEUE DIALOG ====================

    private fun showTransferQueueDialog() {
        val listHost = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 12)
            setPadding(p, p, p, p)
        }

        fun renderQueue() {
            listHost.removeAllViews()
            val jobs = transferManager.getJobs()
            if (jobs.isEmpty()) {
                listHost.addView(
                    UiKit.makeText(
                        ctx,
                        "Antrean transfer kosong.\nUnduh atau unggah berkas untuk melihat progres, jeda, lanjutkan dari offset, atau batalkan.",
                        12.5f,
                        UiKit.COLOR_TEXT_SECONDARY
                    )
                )
                return
            }
            for (job in jobs) {
                listHost.addView(renderTransferJobCard(job), UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
            }
        }

        renderQueue()
        queueDialogRefresh = { renderQueue() }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Antrean Transfer SFTP")
            .setView(ScrollView(ctx).apply {
                addView(listHost)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 380))
            })
            .setNeutralButton("Bersihkan Selesai", null)
            .setNegativeButton("Tutup", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                transferManager.clearFinished()
                renderQueue()
            }
        }
        dialog.setOnDismissListener {
            queueDialogRefresh = null
        }
        dialog.show()
    }

    private fun renderTransferJobCard(job: SftpTransferJob): View {
        val card = UiKit.makeCard(ctx, 10)
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            UiKit.makeText(ctx, "[${job.direction.label}] ${job.fileName}", 13f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                layoutParams = UiKit.lpWeight(1f, horizontal = true)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        )
        val stateBg = when (job.state) {
            TransferState.COMPLETED -> UiKit.COLOR_GREEN_BG
            TransferState.RUNNING -> UiKit.COLOR_ACCENT_DARK
            TransferState.PAUSED -> UiKit.COLOR_AMBER_BG
            TransferState.FAILED -> UiKit.COLOR_RED_BG
            else -> UiKit.COLOR_SURFACE_ALT
        }
        top.addView(UiKit.makeBadge(ctx, job.state.label, stateBg, Color.WHITE))
        card.addView(top)

        val progressText = "${SftpService.formatFileSize(job.transferredBytes)} / ${SftpService.formatFileSize(job.totalBytes)} (${job.progressPercent()}%) • ${job.serverName}"
        card.addView(UiKit.makeText(ctx, progressText, 11f, UiKit.COLOR_TEXT_SECONDARY, mono = true).apply {
            setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 4))
        })

        val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = job.progressPercent()
        }
        card.addView(bar, UiKit.lpMatchWrap(bottomDp = 4, ctx = ctx))

        if (job.errorMessage.isNotBlank()) {
            card.addView(UiKit.makeText(ctx, job.errorMessage, 11f, 0xFFFCA5A5.toInt()))
        }
        if (job.state == TransferState.COMPLETED && job.direction == id.sshku.app.model.TransferDirection.DOWNLOAD) {
            card.addView(UiKit.makeText(ctx, "Tersimpan: ${job.localPath}", 10.5f, UiKit.COLOR_GREEN, mono = true))
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 6), 0, 0)
        }
        if (job.state == TransferState.RUNNING || job.state == TransferState.QUEUED) {
            btnRow.addView(
                UiKit.makeButton(ctx, "Jeda", UiKit.COLOR_AMBER_BG, UiKit.COLOR_AMBER, small = true) {
                    transferManager.pause(job.id)
                }
            )
            UiKit.addSpacer(btnRow, ctx, widthDp = 6)
        }
        if (job.state == TransferState.PAUSED || job.state == TransferState.FAILED) {
            btnRow.addView(
                UiKit.makeButton(ctx, "Lanjutkan (Offset)", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN, small = true) {
                    transferManager.resume(job.id)
                }
            )
            UiKit.addSpacer(btnRow, ctx, widthDp = 6)
        }
        if (job.state != TransferState.COMPLETED && job.state != TransferState.CANCELLED) {
            btnRow.addView(
                UiKit.makeButton(ctx, "Batalkan", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                    transferManager.cancel(job.id)
                }
            )
        }
        if (btnRow.childCount > 0) card.addView(btnRow)
        return card
    }

    // ==================== FILE INFO, UPLOAD, RENAME, DELETE, MKDIR ====================

    private fun showFileInfoDialog(entry: SftpEntry) {
        val typeLabel = when {
            entry.isDirectory -> "Direktori"
            entry.isSymlink -> "Symbolic Link"
            else -> "Berkas"
        }
        val modified = if (entry.modifiedEpochSec > 0) dateFmt.format(Date(entry.modifiedEpochSec * 1000L)) else "-"
        val info = buildString {
            append("Nama: ").append(entry.name).append('\n')
            append("Tipe: ").append(typeLabel).append('\n')
            append("Path: ").append(entry.fullPath).append('\n')
            append("Ukuran: ").append(SftpService.formatFileSize(entry.sizeBytes))
                .append(" (").append(entry.sizeBytes).append(" byte)\n")
            append("Izin: ").append(entry.permissionsString)
                .append(" (").append(entry.octalPermissions).append(")\n")
            append("Diubah: ").append(modified)
        }
        AlertDialog.Builder(ctx)
            .setTitle("Info Berkas")
            .setMessage(info)
            .setNeutralButton("Salin Path") { _, _ -> UiKit.copyToClipboard(ctx, "SFTP Path", entry.fullPath) }
            .setPositiveButton("Tutup", null)
            .show()
    }

    private fun showProLockDialog(featureName: String) {
        AlertDialog.Builder(ctx)
            .setTitle("Fitur Pro Diperlukan")
            .setMessage("$featureName tidak tersedia di mode Free SFTP (browse-only teaser).\n\nUpgrade ke Pro (${Tier.PRO.priceLabel}) untuk mengaktifkan seluruh fitur SFTP.")
            .setNegativeButton("Tutup", null)
            .setPositiveButton("Lihat Paket Pro") { _, _ -> onOpenPaywall(Tier.PRO) }
            .show()
    }

    fun getAppDownloadDir(): File {
        val ext = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        val dir = ext ?: File(ctx.filesDir, "downloads")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getUploadStageDir(): File {
        val dir = File(ctx.cacheDir, "sftp_upload_stage")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun handlePickedUploadUri(uri: Uri) {
        val server = prefs.getSelectedServer() ?: return
        val targetDir = currentPath ?: return
        if (!TierPolicy.canUseSftpFileActions(prefs.getTier())) {
            showProLockDialog("Unggah berkas (Upload)")
            return
        }

        val fileName = resolveDisplayName(uri) ?: "upload_${System.currentTimeMillis()}"
        val cleanName = SftpService.sanitizeName(fileName) ?: "upload_${System.currentTimeMillis()}"
        AlertDialog.Builder(ctx)
            .setTitle("Konfirmasi Upload (Antrean Streaming)")
            .setMessage("Unggah berkas '$cleanName' ke direktori:\n$targetDir ?")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Upload") { _, _ ->
                stageAndEnqueueUpload(server.id, server.name, targetDir, cleanName, uri)
            }
            .show()
    }

    private fun stageAndEnqueueUpload(
        serverId: String,
        serverName: String,
        targetDir: String,
        fileName: String,
        uri: Uri
    ) {
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Menyiapkan berkas '$fileName' untuk antrean streaming…"))
        executor.execute {
            val stagedFile = File(getUploadStageDir(), "${System.currentTimeMillis()}_$fileName")
            val copiedOk = try {
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(stagedFile).use { fos ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            fos.write(buf, 0, n)
                        }
                        fos.flush()
                    }
                    true
                } ?: false
            } catch (_: Exception) {
                stagedFile.delete()
                false
            }
            mainHandler.post {
                stateHost.removeAllViews()
                if (!copiedOk) {
                    Toast.makeText(ctx, "Gagal membaca berkas lokal yang dipilih.", Toast.LENGTH_LONG).show()
                    return@post
                }
                transferManager.enqueueUpload(serverId, serverName, fileName, targetDir, stagedFile)
                Toast.makeText(ctx, "'$fileName' ditambahkan ke antrean unggahan", Toast.LENGTH_SHORT).show()
                showTransferQueueDialog()
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun showRenameDialog(entry: SftpEntry) {
        val input = UiKit.makeInput(ctx, "Nama baru", entry.name)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Objek: ${entry.fullPath}", 12f, UiKit.COLOR_TEXT_SECONDARY, mono = true))
            UiKit.addSpacer(this, ctx, heightDp = 8)
            addView(input, UiKit.lpMatchWrap())
        }
        AlertDialog.Builder(ctx)
            .setTitle("Ubah Nama '${entry.name}'")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Lanjut") { _, _ ->
                val newName = input.text.toString().trim()
                if (SftpService.sanitizeName(newName) == null) {
                    Toast.makeText(ctx, "Nama tidak valid", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                AlertDialog.Builder(ctx)
                    .setTitle("Konfirmasi Ubah Nama")
                    .setMessage("Ubah nama '${entry.name}' menjadi '$newName'?")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Ubah Nama") { _, _ -> executeRename(entry, newName) }
                    .show()
            }
            .show()
    }

    private fun executeRename(entry: SftpEntry, newName: String) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Mengubah nama '${entry.name}' → '$newName'…"))
        executor.execute {
            val res = sftpService.renameEntry(server, entry, newName)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Nama diubah menjadi '$newName'", Toast.LENGTH_SHORT).show()
                        loadDirectory(currentPath)
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeRename(entry, newName) })
                    }
                }
            }
        }
    }

    private fun confirmDeleteEntry(entry: SftpEntry) {
        val kind = if (entry.isDirectory) "folder" else "berkas"
        AlertDialog.Builder(ctx)
            .setTitle("Konfirmasi Hapus")
            .setMessage("Hapus $kind '${entry.name}' di path:\n${entry.fullPath}\n\nAksi destruktif ini tidak dapat dibatalkan.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ -> executeDelete(entry) }
            .show()
    }

    private fun executeDelete(entry: SftpEntry) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Menghapus '${entry.name}'…"))
        executor.execute {
            val res = sftpService.deleteEntry(server, entry)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "'${entry.name}' dihapus", Toast.LENGTH_SHORT).show()
                        loadDirectory(currentPath)
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeDelete(entry) })
                    }
                }
            }
        }
    }

    private fun showMkdirDialog() {
        val dir = currentPath ?: return
        val input = UiKit.makeInput(ctx, "Nama folder baru")
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            addView(UiKit.makeText(ctx, "Lokasi: $dir", 12f, UiKit.COLOR_TEXT_SECONDARY, mono = true))
            UiKit.addSpacer(this, ctx, heightDp = 8)
            addView(input, UiKit.lpMatchWrap())
        }
        AlertDialog.Builder(ctx)
            .setTitle("Buat Folder Baru (mkdir)")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Buat") { _, _ ->
                val folderName = input.text.toString().trim()
                if (SftpService.sanitizeName(folderName) == null) {
                    Toast.makeText(ctx, "Nama folder tidak valid", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val full = SftpService.joinPath(dir, folderName)
                AlertDialog.Builder(ctx)
                    .setTitle("Konfirmasi Buat Folder")
                    .setMessage("Buat folder baru '$folderName' di:\n$full ?")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Konfirmasi") { _, _ -> executeMkdir(dir, folderName) }
                    .show()
            }
            .show()
    }

    private fun executeMkdir(parentDir: String, folderName: String) {
        val server = prefs.getSelectedServer() ?: return
        stateHost.removeAllViews()
        stateHost.addView(UiKit.makeLoadingView(ctx, "Membuat folder '$folderName'…"))
        executor.execute {
            val res = sftpService.makeDirectory(server, parentDir, folderName)
            mainHandler.post {
                stateHost.removeAllViews()
                when (res) {
                    is SshResult.Success -> {
                        Toast.makeText(ctx, "Folder '$folderName' dibuat", Toast.LENGTH_SHORT).show()
                        loadDirectory(currentPath)
                    }
                    is SshResult.Failure -> {
                        stateHost.addView(UiKit.makeErrorCard(ctx, res.error) { executeMkdir(parentDir, folderName) })
                    }
                }
            }
        }
    }
}
