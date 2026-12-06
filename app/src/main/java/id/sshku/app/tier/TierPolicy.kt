package id.sshku.app.tier

import id.sshku.app.model.Tier

enum class FeatureGate(
    val requiredTier: Tier,
    val title: String,
    val description: String
) {
    DOCKER_CONTAINERS(
        Tier.FREE,
        "Docker Containers",
        "Daftar container, start/stop/restart/remove, dan logs gratis untuk semua pengguna."
    ),
    DOCKER_IMAGES(
        Tier.PRO,
        "Docker Images",
        "Lihat daftar image, pull image baru, dan hapus image dengan konfirmasi."
    ),
    DOCKER_VOLUMES(
        Tier.PRO,
        "Docker Volumes",
        "Lihat dan inspeksi daftar volume Docker di server."
    ),
    DOCKER_NETWORKS(
        Tier.PRO,
        "Docker Networks",
        "Lihat daftar network Docker, inspect, buat, hapus terkonfirmasi, serta connect/disconnect container."
    ),
    DOCKER_EXEC(
        Tier.PRO,
        "Docker Container Exec",
        "Jalankan perintah interaktif langsung di dalam container yang berjalan."
    ),
    DOCKER_STATS(
        Tier.PREMIUM,
        "Docker Live Stats (CPU/RAM)",
        "Pantau penggunaan CPU, memori, dan I/O container secara berkala (otomatis jeda saat aplikasi di latar)."
    ),
    DOCKER_COMPOSE(
        Tier.PREMIUM,
        "Docker Compose",
        "Deteksi project Compose dan jalankan aksi up, down, serta restart terkonfirmasi."
    ),
    DOCKER_WIZARD(
        Tier.PREMIUM,
        "Container Creation Wizard",
        "Buat container baru langkah demi langkah (Image → Nama → Port → Env → Review → Create)."
    ),
    DOCKER_FORMULAS(
        Tier.PREMIUM,
        "Docker Formulas (1-Ketuk)",
        "Deploy layanan populer satu ketuk (Nginx, Redis, PostgreSQL, Portainer, dll.)."
    ),
    SFTP_FULL(
        Tier.PRO,
        "SFTP Penuh & Antrean Transfer",
        "Akses semua server tanpa batas kedalaman, upload/download antrean (pause/resume/cancel), bulk download, chmod, bookmark, copy/move."
    ),
    SFTP_TEXT_EDITOR(
        Tier.PREMIUM,
        "Editor Teks SFTP",
        "Buka dan simpan berkas teks langsung dari server dengan penyorotan sintaks yaml/json/env/sh."
    ),
    AI_AGENT_TERMINAL(
        Tier.PREMIUM,
        "AI Agent Terminal (BYOK)",
        "Ubah bahasa alami menjadi perintah SSH via OpenAI/Gemini/Claude dengan preview, klasifikasi risiko, blocklist destruktif, dan konfirmasi eksplisit."
    )
}

object TierPolicy {
    const val FREE_SFTP_MAX_DEPTH = 2

    fun isFeatureAllowed(currentTier: Tier, gate: FeatureGate): Boolean {
        return currentTier.isAtLeast(gate.requiredTier)
    }

    /**
     * Docker Sprint 1 (Containers list, actions, logs) is completely Free across all tiers.
     */
    fun isDockerAllowed(@Suppress("UNUSED_PARAMETER") tier: Tier): Boolean = true

    fun isDockerProAllowed(tier: Tier): Boolean = tier.isAtLeast(Tier.PRO)

    fun isDockerPremiumAllowed(tier: Tier): Boolean = tier.isAtLeast(Tier.PREMIUM)

    fun isSftpEditorAllowed(tier: Tier): Boolean = tier.isAtLeast(Tier.PREMIUM)

    fun isAiAgentAllowed(tier: Tier): Boolean = tier.isAtLeast(Tier.PREMIUM)

    /**
     * On Free tier, SFTP teaser only allows browsing the first server (index 0).
     */
    fun canBrowseSftpServer(tier: Tier, serverIndex: Int): Boolean {
        if (serverIndex < 0) return false
        return tier != Tier.FREE || serverIndex == 0
    }

    /**
     * On Free tier, SFTP browse depth is limited to 2 levels from the initial base path.
     * Navigating outside (above) basePath or deeper than 2 levels below basePath is blocked.
     */
    fun canEnterSftpPath(tier: Tier, basePath: String, targetPath: String): Boolean {
        if (tier != Tier.FREE) return true
        val relDepth = relativeDepthFromBase(basePath, targetPath)
        return relDepth != null && relDepth in 0..FREE_SFTP_MAX_DEPTH
    }

    /**
     * File mutations and transfers (download, upload, delete, rename, mkdir, chmod, copy/move, queue)
     * are locked in Free SFTP teaser mode.
     */
    fun canUseSftpFileActions(tier: Tier): Boolean {
        return tier.isAtLeast(Tier.PRO)
    }

    /**
     * Returns depth of targetPath below basePath:
     * - 0 when targetPath == basePath
     * - 1 for direct child, 2 for grandchild, etc.
     * - null when targetPath is outside/above basePath.
     */
    fun relativeDepthFromBase(basePath: String, targetPath: String): Int? {
        val normBase = normalizePath(basePath)
        val normTarget = normalizePath(targetPath)
        if (normTarget == normBase) return 0

        val baseSegs = pathSegments(normBase)
        val targetSegs = pathSegments(normTarget)
        if (targetSegs.size < baseSegs.size) return null

        for (i in baseSegs.indices) {
            if (targetSegs[i] != baseSegs[i]) return null
        }
        return targetSegs.size - baseSegs.size
    }

    fun normalizePath(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return "/"
        val collapsed = trimmed.replace(Regex("/+"), "/")
        return if (collapsed.length > 1 && collapsed.endsWith("/")) {
            collapsed.dropLast(1)
        } else {
            collapsed
        }
    }

    fun pathSegments(path: String): List<String> {
        val norm = normalizePath(path)
        if (norm == "/") return emptyList()
        return norm.trim('/').split('/').filter { it.isNotEmpty() }
    }
}
