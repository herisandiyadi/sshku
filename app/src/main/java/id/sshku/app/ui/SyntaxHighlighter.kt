package id.sshku.app.ui

import android.text.Editable
import android.text.Spannable
import android.text.style.ForegroundColorSpan
import java.util.Locale

enum class EditorLang(val label: String) {
    YAML("YAML"),
    JSON("JSON"),
    ENV("ENV"),
    SHELL("SHELL"),
    PLAIN("TEXT")
}

/**
 * Simple, fast syntax highlighter for SFTP Premium Text Editor supporting
 * yaml/yml, json, env, and sh/bash files.
 */
object SyntaxHighlighter {

    private const val COLOR_COMMENT = 0xFF64748B.toInt()
    private const val COLOR_KEY = 0xFF38BDF8.toInt()
    private const val COLOR_STRING = 0xFF86EFAC.toInt()
    private const val COLOR_NUMBER = 0xFFFBBF24.toInt()
    private const val COLOR_KEYWORD = 0xFFC084FC.toInt()
    private const val COLOR_VAR = 0xFFF472B6.toInt()

    private val JSON_KEY = Regex("\"([^\"\\\\]|\\\\.)*\"\\s*(?=:)")
    private val JSON_STR = Regex(":\\s*\"([^\"\\\\]|\\\\.)*\"")
    private val JSON_NUM_BOOL = Regex("\\b(true|false|null|-?\\d+(\\.\\d+)?)\\b")

    private val YAML_COMMENT = Regex("#.*$", RegexOption.MULTILINE)
    private val YAML_KEY = Regex("^\\s*[a-zA-Z0-9_.-]+(?=\\s*:)", RegexOption.MULTILINE)
    private val YAML_BOOL_NUM = Regex("\\b(true|false|yes|no|null|\\d+(\\.\\d+)?)\\b")
    private val QUOTED_STR = Regex("(\"([^\"\\\\]|\\\\.)*\"|'[^']*')")

    private val ENV_COMMENT = Regex("^\\s*#.*$", RegexOption.MULTILINE)
    private val ENV_KEY = Regex("^\\s*(?:export\\s+)?[A-Za-z_][A-Za-z0-9_]*(?=\\s*=)", RegexOption.MULTILINE)

    private val SH_COMMENT = Regex("#.*$", RegexOption.MULTILINE)
    private val SH_KEYWORDS = Regex("\\b(if|then|else|elif|fi|for|while|do|done|case|esac|function|return|export|local|echo|exit|set|cd|sudo)\\b")
    private val SH_VAR = Regex("\\$(\\{[A-Za-z0-9_]+\\}|[A-Za-z_][A-Za-z0-9_]*)")

    fun detectLanguage(fileName: String): EditorLang {
        val lower = fileName.lowercase(Locale.US)
        return when {
            lower.endsWith(".yml") || lower.endsWith(".yaml") -> EditorLang.YAML
            lower.endsWith(".json") -> EditorLang.JSON
            lower == ".env" || lower.endsWith(".env") || lower.startsWith(".env.") || lower.endsWith(".ini") || lower.endsWith(".conf") -> EditorLang.ENV
            lower.endsWith(".sh") || lower.endsWith(".bash") || lower.endsWith(".zsh") || lower == "bashrc" || lower == ".bashrc" || lower == ".profile" -> EditorLang.SHELL
            else -> EditorLang.PLAIN
        }
    }

    fun applyHighlight(editable: Editable, lang: EditorLang) {
        val existing = editable.getSpans(0, editable.length, ForegroundColorSpan::class.java)
        for (span in existing) {
            editable.removeSpan(span)
        }
        if (lang == EditorLang.PLAIN || editable.length > 100_000) return

        val text = editable.toString()

        fun colorize(regex: Regex, color: Int) {
            for (m in regex.findAll(text)) {
                val start = m.range.first
                val end = m.range.last + 1
                if (start in 0 until end && end <= editable.length) {
                    editable.setSpan(
                        ForegroundColorSpan(color),
                        start,
                        end,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
        }

        when (lang) {
            EditorLang.JSON -> {
                colorize(JSON_NUM_BOOL, COLOR_NUMBER)
                colorize(JSON_STR, COLOR_STRING)
                colorize(JSON_KEY, COLOR_KEY)
            }
            EditorLang.YAML -> {
                colorize(YAML_BOOL_NUM, COLOR_NUMBER)
                colorize(QUOTED_STR, COLOR_STRING)
                colorize(YAML_KEY, COLOR_KEY)
                colorize(YAML_COMMENT, COLOR_COMMENT)
            }
            EditorLang.ENV -> {
                colorize(QUOTED_STR, COLOR_STRING)
                colorize(ENV_KEY, COLOR_KEY)
                colorize(ENV_COMMENT, COLOR_COMMENT)
            }
            EditorLang.SHELL -> {
                colorize(SH_KEYWORDS, COLOR_KEYWORD)
                colorize(SH_VAR, COLOR_VAR)
                colorize(QUOTED_STR, COLOR_STRING)
                colorize(SH_COMMENT, COLOR_COMMENT)
            }
            EditorLang.PLAIN -> {}
        }
    }
}
