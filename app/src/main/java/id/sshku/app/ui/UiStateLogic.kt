package id.sshku.app.ui

import id.sshku.app.model.DockerContainer
import id.sshku.app.model.DockerNetwork
import id.sshku.app.model.DockerProbeResult
import id.sshku.app.model.DockerRoute
import id.sshku.app.model.SftpEntry
import id.sshku.app.model.SftpSortBy
import id.sshku.app.model.Tier
import id.sshku.app.service.SftpService
import id.sshku.app.tier.FeatureGate
import id.sshku.app.tier.TierPolicy

enum class BadgeTone {
    POSITIVE,
    INFO,
    WARNING,
    DANGER,
    NEUTRAL
}

data class DockerRouteBadgeModel(
    val label: String,
    val tone: BadgeTone,
    val detail: String
)

data class DockerContainerListViewState(
    val items: List<DockerContainer>,
    val showCacheBanner: Boolean,
    val cacheBannerText: String,
    val showEmptyState: Boolean
)

/**
 * Pure UI-state helpers for DockerTabView (shared between Android UI and JVM unit tests).
 */
object DockerUiState {

    fun filterContainers(containers: List<DockerContainer>, query: String): List<DockerContainer> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return containers
        return containers.filter {
            it.name.lowercase().contains(q) ||
                it.image.lowercase().contains(q) ||
                it.shortId.lowercase().contains(q) ||
                it.status.lowercase().contains(q)
        }
    }

    fun filterNetworks(networks: List<DockerNetwork>, query: String): List<DockerNetwork> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return networks
        return networks.filter {
            it.name.lowercase().contains(q) ||
                it.driver.lowercase().contains(q) ||
                it.shortId.lowercase().contains(q) ||
                it.scope.lowercase().contains(q)
        }
    }

    fun routeBadge(probe: DockerProbeResult?, probing: Boolean): DockerRouteBadgeModel {
        if (probing && probe == null) {
            return DockerRouteBadgeModel(
                label = "Probe: Memeriksa jalur…",
                tone = BadgeTone.NEUTRAL,
                detail = "Memeriksa ketersediaan Docker via SSH dan deteksi docker_commander_server."
            )
        }
        if (probe == null) {
            return DockerRouteBadgeModel(
                label = "Jalur: Belum diprobe",
                tone = BadgeTone.NEUTRAL,
                detail = "Ketuk untuk menjalankan probe koneksi Docker pada server aktif."
            )
        }
        return when (probe.route) {
            DockerRoute.SSH_FALLBACK -> DockerRouteBadgeModel(
                label = probe.route.badgeLabel,
                tone = BadgeTone.POSITIVE,
                detail = probe.detail
            )
            DockerRoute.COMMANDER_DETECTED_SSH_ROUTE -> DockerRouteBadgeModel(
                label = probe.route.badgeLabel,
                tone = BadgeTone.WARNING,
                detail = probe.detail
            )
            DockerRoute.UNAVAILABLE -> DockerRouteBadgeModel(
                label = probe.route.badgeLabel,
                tone = BadgeTone.DANGER,
                detail = probe.detail
            )
        }
    }

    fun isSubTabUnlocked(tier: Tier, gate: FeatureGate): Boolean {
        return TierPolicy.isFeatureAllowed(tier, gate)
    }

    fun shouldPollStats(
        tabVisible: Boolean,
        appInForeground: Boolean,
        isStatsTab: Boolean,
        pollingEnabled: Boolean,
        tier: Tier,
        hasServer: Boolean
    ): Boolean {
        return tabVisible &&
            appInForeground &&
            isStatsTab &&
            pollingEnabled &&
            hasServer &&
            TierPolicy.isFeatureAllowed(tier, FeatureGate.DOCKER_STATS)
    }

    fun resolveErrorCacheFallback(
        cached: List<DockerContainer>,
        query: String,
        savedTimeLabel: String
    ): DockerContainerListViewState {
        if (cached.isEmpty()) {
            return DockerContainerListViewState(
                items = emptyList(),
                showCacheBanner = false,
                cacheBannerText = "",
                showEmptyState = false
            )
        }
        val filtered = filterContainers(cached, query)
        return DockerContainerListViewState(
            items = filtered,
            showCacheBanner = true,
            cacheBannerText = "Offline/Error — menampilkan cache $savedTimeLabel (${cached.size} container)",
            showEmptyState = false
        )
    }

    fun canDeleteNetwork(network: DockerNetwork): Boolean = !network.isBuiltIn()
}

data class SftpBreadcrumbSegment(
    val label: String,
    val fullPath: String
)

data class SftpBrowserState(
    val currentPath: String? = null,
    val basePath: String? = null,
    val rawEntries: List<SftpEntry> = emptyList(),
    val visibleEntries: List<SftpEntry> = emptyList(),
    val query: String = "",
    val showHidden: Boolean = false,
    val isGridView: Boolean = false,
    val sortBy: SftpSortBy = SftpSortBy.NAME,
    val sortAsc: Boolean = true,
    val bulkMode: Boolean = false,
    val selectedPaths: Set<String> = emptySet()
)

/**
 * Pure UI-state helpers for SftpTabView (shared between Android UI and JVM unit tests).
 */
object SftpUiState {

    fun buildBreadcrumbs(rawPath: String): List<SftpBreadcrumbSegment> {
        val norm = TierPolicy.normalizePath(rawPath)
        val result = ArrayList<SftpBreadcrumbSegment>()
        result.add(SftpBreadcrumbSegment("/", "/"))
        if (norm == "/") return result

        val segs = TierPolicy.pathSegments(norm)
        val acc = StringBuilder()
        for (seg in segs) {
            acc.append('/').append(seg)
            result.add(SftpBreadcrumbSegment(seg, acc.toString()))
        }
        return result
    }

    fun applyViewOptions(state: SftpBrowserState): SftpBrowserState {
        val visible = SftpService.filterAndSortEntries(
            entries = state.rawEntries,
            query = state.query,
            showHidden = state.showHidden,
            sortBy = state.sortBy,
            ascending = state.sortAsc
        )
        return state.copy(visibleEntries = visible)
    }

    fun toggleBulkSelection(state: SftpBrowserState, entry: SftpEntry): SftpBrowserState {
        if (entry.isDirectory) return state
        val next = LinkedHashSet(state.selectedPaths)
        if (!next.add(entry.fullPath)) {
            next.remove(entry.fullPath)
        }
        return state.copy(selectedPaths = next)
    }

    fun selectAllVisibleFiles(state: SftpBrowserState): SftpBrowserState {
        val files = state.visibleEntries.filter { !it.isDirectory }.map { it.fullPath }.toSet()
        return state.copy(selectedPaths = files)
    }

    fun clearBulkSelection(state: SftpBrowserState, exitBulkMode: Boolean = false): SftpBrowserState {
        return state.copy(
            bulkMode = if (exitBulkMode) false else state.bulkMode,
            selectedPaths = emptySet()
        )
    }

    /**
     * On permission denied, timeout, or connection lost, SFTP browser MUST keep its
     * currentPath and previously loaded directory listing instead of resetting to root.
     */
    fun preserveOnDirectoryError(state: SftpBrowserState): SftpBrowserState {
        return state
    }

    fun formatQueueBadge(activeCount: Int, totalCount: Int): String {
        return if (activeCount > 0) "Antrean ($activeCount/$totalCount)" else "Antrean ($totalCount)"
    }

    fun canUseServer(tier: Tier, serverIndex: Int): Boolean {
        return TierPolicy.canBrowseSftpServer(tier, serverIndex)
    }

    fun canNavigateToPath(tier: Tier, basePath: String?, targetPath: String): Boolean {
        if (tier != Tier.FREE) return true
        val effectiveBase = basePath ?: targetPath
        return TierPolicy.canEnterSftpPath(tier, effectiveBase, targetPath)
    }
}
