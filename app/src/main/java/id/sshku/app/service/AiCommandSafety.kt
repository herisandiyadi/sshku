package id.sshku.app.service

import id.sshku.app.model.AiRiskLevel
import id.sshku.app.model.AiSafetyAssessment

/**
 * Evaluates AI-generated (or user-edited) shell commands before execution:
 * 1. Hard-blocks destructive patterns (blocklist) so they can never be executed.
 * 2. Classifies every command into SAFE, CAUTION, or DANGEROUS.
 */
object AiCommandSafety {

    private data class Rule(val id: String, val pattern: Regex, val reason: String)

    private val BLOCKLIST_RULES: List<Rule> = listOf(
        Rule(
            "rm_root",
            Regex("""(?i)\brm\s+[^\n;|&]*(-[a-z]*r[a-z]*f[a-z]*|-[a-z]*f[a-z]*r[a-z]*|--recursive[^\n;|&]*--force|--no-preserve-root)[^\n;|&]*(\s+/(\s*$|\*|[;&|])|\s+/\*)"""),
            "Diblokir: penghapusan rekursif direktori root (rm -rf /)."
        ),
        Rule(
            "rm_no_preserve_root",
            Regex("""(?i)--no-preserve-root"""),
            "Diblokir: opsi --no-preserve-root sangat destruktif."
        ),
        Rule(
            "fork_bomb",
            Regex(""":\(\)\s*\{\s*:\s*\|\s*:\s*&\s*\}\s*;\s*:"""),
            "Diblokir: pola fork bomb terdeteksi."
        ),
        Rule(
            "dd_block_device",
            Regex("""(?i)\bdd\b[^\n;|&]*\bof=/dev/(sd[a-z]|vd[a-z]|hd[a-z]|nvme\d|mmcblk\d|xvd[a-z])"""),
            "Diblokir: penulisan mentah langsung ke block device (/dev/...)."
        ),
        Rule(
            "mkfs_device",
            Regex("""(?i)\b(mkfs(\.[a-z0-9]+)?|wipefs|fdisk|parted|shred)\b[^\n;|&]*(/dev/)"""),
            "Diblokir: memformat atau menghapus partisi disk (/dev/...)."
        ),
        Rule(
            "redirect_block_device",
            Regex("""(?i)>\s*/dev/(sd[a-z]|vd[a-z]|nvme\d|mmcblk\d)"""),
            "Diblokir: overwrite langsung ke block device."
        ),
        Rule(
            "chmod_chown_root",
            Regex("""(?i)\b(chmod|chown)\s+[^\n;|&]*(-R|--recursive)[^\n;|&]*\s+/(\s*$|[;&|])"""),
            "Diblokir: perubahan izin/kepemilikan rekursif pada root (/)."
        ),
        Rule(
            "pipe_remote_shell",
            Regex("""(?i)\b(curl|wget)\b[^\n|]*\|\s*(sudo\s+)?(sh|bash|zsh|dash)\b"""),
            "Diblokir: eksekusi langsung skrip jarak jauh melalui pipe ke shell (curl/wget | sh)."
        ),
        Rule(
            "system_power_halt",
            Regex("""(?i)(^|[;&|\s])(sudo\s+)?(shutdown|poweroff|halt|reboot|init\s+0|telinit\s+0|systemctl\s+(poweroff|halt|reboot))\b"""),
            "Diblokir: perintah mematikan atau me-reboot server tidak diizinkan lewat AI Agent."
        ),
        Rule(
            "mv_root_null",
            Regex("""(?i)\bmv\s+[^\n;|&]*\s+/\s+/dev/null"""),
            "Diblokir: memindahkan direktori root ke /dev/null."
        )
    )

    private val DANGEROUS_RULES: List<Rule> = listOf(
        Rule("rm_recursive_force", Regex("""(?i)\brm\s+[^\n;|&]*(-[a-z]*r[a-z]*f|-[a-z]*f[a-z]*r)"""), "Penghapusan rekursif paksa (rm -rf) berisiko kehilangan data permanen."),
        Rule("docker_prune_all", Regex("""(?i)\bdocker\s+(system|volume)\s+prune\b"""), "Menghapus resource Docker secara massal (prune)."),
        Rule("firewall_flush", Regex("""(?i)\b(iptables\s+-F|ufw\s+disable|nft\s+flush\s+ruleset)\b"""), "Mengubah/mematikan firewall dapat memutus akses SSH."),
        Rule("db_drop_truncate", Regex("""(?i)\b(DROP\s+(DATABASE|TABLE)|TRUNCATE\s+TABLE)\b"""), "Perintah SQL destruktif (DROP/TRUNCATE)."),
        Rule("chmod_777", Regex("""(?i)\bchmod\s+[^\n;|&]*777\b"""), "Memberi izin 777 membuka akses tulis publik."),
        Rule("kill_all_or_pid1", Regex("""(?i)\b(kill\s+-9\s+1\b|killall\b|pkill\s+-9\b)"""), "Menghentikan proses secara paksa (SIGKILL)."),
        Rule("user_password_change", Regex("""(?i)\b(passwd|userdel|usermod|visudo)\b"""), "Mengubah akun/kredensial sistem.")
    )

    private val CAUTION_RULES: List<Rule> = listOf(
        Rule("sudo_usage", Regex("""(?i)\bsudo\b"""), "Menggunakan hak akses root (sudo)."),
        Rule("file_modify", Regex("""(?i)(^|[;&|\s])(rm|mv|cp|chmod|chown|mkdir|rmdir|touch|ln|sed\s+-i|tee)\b"""), "Mengubah berkas atau direktori di server."),
        Rule("service_control", Regex("""(?i)\b(systemctl\s+(start|stop|restart|reload|enable|disable)|service\s+\S+\s+(start|stop|restart))\b"""), "Mengubah status layanan sistem."),
        Rule("docker_mutate", Regex("""(?i)\bdocker\s+(run|start|stop|restart|rm|rmi|pull|exec|compose\s+(up|down|restart))\b"""), "Mengubah status container/image Docker."),
        Rule("pkg_manager", Regex("""(?i)\b(apt|apt-get|yum|dnf|apk|pip|npm)\s+(install|remove|purge|upgrade|uninstall)\b"""), "Mengubah paket terpasang di sistem."),
        Rule("shell_redirect", Regex("""(>>?|\|)"""), "Mengandung pengalihan output (redirect) atau pipeline."),
        Rule("kill_proc", Regex("""(?i)\bkill\b"""), "Mengirim sinyal ke proses berjalan.")
    )

    private val SAFE_ONLY_PREFIXES = setOf(
        "ls", "ll", "pwd", "whoami", "id", "uname", "uptime", "date", "hostname",
        "df", "du", "free", "top", "htop", "ps", "ss", "netstat", "ip", "ifconfig",
        "cat", "head", "tail", "less", "wc", "grep", "egrep", "fgrep", "find", "stat",
        "file", "which", "whereis", "env", "printenv", "lscpu", "lsblk", "lsof",
        "journalctl", "dmesg", "last", "w", "who", "echo"
    )

    fun assess(rawCommand: String): AiSafetyAssessment {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) {
            return AiSafetyAssessment(
                riskLevel = AiRiskLevel.DANGEROUS,
                isBlocked = true,
                reason = "Perintah kosong tidak dapat dijalankan.",
                matchedRule = "empty"
            )
        }

        // 1. Check hard blocklist first
        for (rule in BLOCKLIST_RULES) {
            if (rule.pattern.containsMatchIn(cmd)) {
                return AiSafetyAssessment(
                    riskLevel = AiRiskLevel.DANGEROUS,
                    isBlocked = true,
                    reason = rule.reason,
                    matchedRule = rule.id
                )
            }
        }

        // 2. Check dangerous (not blocked, but high risk warning)
        for (rule in DANGEROUS_RULES) {
            if (rule.pattern.containsMatchIn(cmd)) {
                return AiSafetyAssessment(
                    riskLevel = AiRiskLevel.DANGEROUS,
                    isBlocked = false,
                    reason = rule.reason,
                    matchedRule = rule.id
                )
            }
        }

        // 3. Check caution (mutating or elevated commands)
        for (rule in CAUTION_RULES) {
            if (rule.pattern.containsMatchIn(cmd)) {
                // Allow pure read-only pipes of safe commands (e.g. "ps aux | grep nginx") as SAFE
                if (rule.id == "shell_redirect" && isReadOnlyPipeline(cmd)) {
                    continue
                }
                return AiSafetyAssessment(
                    riskLevel = AiRiskLevel.CAUTION,
                    isBlocked = false,
                    reason = rule.reason,
                    matchedRule = rule.id
                )
            }
        }

        // 4. Verify known read-only command patterns for SAFE, else CAUTION
        if (isReadOnlyCommand(cmd)) {
            return AiSafetyAssessment(
                riskLevel = AiRiskLevel.SAFE,
                isBlocked = false,
                reason = "Perintah inspeksi/baca saja tanpa mengubah status sistem.",
                matchedRule = "readonly"
            )
        }

        return AiSafetyAssessment(
            riskLevel = AiRiskLevel.CAUTION,
            isBlocked = false,
            reason = "Periksa perintah dengan saksama sebelum mengonfirmasi eksekusi.",
            matchedRule = "default_caution"
        )
    }

    private fun isReadOnlyPipeline(cmd: String): Boolean {
        if (cmd.contains(">") || cmd.contains(";") || cmd.contains("&&") || cmd.contains("||") || cmd.contains("`") || cmd.contains("\$(")) {
            return false
        }
        val stages = cmd.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        return stages.isNotEmpty() && stages.all { isReadOnlyCommand(it) }
    }

    private fun isReadOnlyCommand(segment: String): Boolean {
        val trimmed = segment.trim()
        if (trimmed.contains(";") || trimmed.contains("&&") || trimmed.contains("||") || trimmed.contains(">") || trimmed.contains("`") || trimmed.contains("\$(")) {
            return false
        }
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return false
        val first = tokens[0].lowercase()
        if (first in SAFE_ONLY_PREFIXES) return true
        if (first == "docker") {
            val sub = tokens.getOrNull(1)?.lowercase() ?: return false
            return sub in setOf("ps", "images", "logs", "stats", "info", "version", "inspect", "volume", "network") &&
                !tokens.contains("rm") && !tokens.contains("prune") && !tokens.contains("create")
        }
        if (first == "systemctl") {
            val sub = tokens.getOrNull(1)?.lowercase() ?: return false
            return sub in setOf("status", "list-units", "is-active", "is-enabled")
        }
        return false
    }
}
