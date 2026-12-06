package id.sshku.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.SftpEntry
import id.sshku.app.model.SshResult
import id.sshku.app.service.SftpService
import java.util.concurrent.ExecutorService

/**
 * Premium SFTP Text Editor with simple syntax highlighting (yaml/json/env/sh)
 * and unsaved-changes indicator + close confirmation.
 */
object SftpTextEditorDialog {

    fun open(
        ctx: Context,
        server: ServerConfig,
        entry: SftpEntry,
        sftpService: SftpService,
        executor: ExecutorService,
        mainHandler: Handler,
        onSaved: () -> Unit
    ) {
        val lang = SyntaxHighlighter.detectLanguage(entry.name)
        var originalContent = ""
        var isDirty = false
        var suppressWatcher = false
        var isSaving = false

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 12)
            setPadding(p, p, p, p)
            setBackgroundColor(UiKit.COLOR_BG)
        }

        val statusBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(ctx, 8))
        }
        val langBadge = UiKit.makeBadge(ctx, lang.label, UiKit.COLOR_PURPLE_BG, UiKit.COLOR_PURPLE)
        val dirtyBadge = UiKit.makeBadge(ctx, "Memuat…", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_SECONDARY)
        statusBar.addView(langBadge)
        UiKit.addSpacer(statusBar, ctx, widthDp = 8)
        statusBar.addView(dirtyBadge)
        root.addView(statusBar)

        root.addView(
            UiKit.makeText(ctx, entry.fullPath, 11f, UiKit.COLOR_TEXT_SECONDARY, mono = true).apply {
                setPadding(0, 0, 0, UiKit.dp(ctx, 8))
            }
        )

        val errHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(errHost)

        val editor = EditText(ctx).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(UiKit.COLOR_TEXT_PRIMARY)
            setBackgroundColor(UiKit.COLOR_CONSOLE_BG)
            gravity = Gravity.TOP or Gravity.START
            isSingleLine = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setHorizontallyScrolling(false)
            val p = UiKit.dp(ctx, 10)
            setPadding(p, p, p, p)
            minLines = 14
            isEnabled = false
            setText("Memuat isi berkas '${entry.name}'…")
        }

        val scroll = ScrollView(ctx).apply {
            background = UiKit.roundedBg(ctx, UiKit.COLOR_CONSOLE_BG, 8, UiKit.COLOR_BORDER, 1)
            addView(editor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UiKit.dp(ctx, 340)
            )
        }
        root.addView(scroll)

        fun updateDirtyBadge() {
            if (isDirty) {
                dirtyBadge.text = "● Belum disimpan"
                dirtyBadge.background = UiKit.roundedBg(ctx, UiKit.COLOR_AMBER_BG, 20)
                dirtyBadge.setTextColor(UiKit.COLOR_AMBER)
            } else {
                dirtyBadge.text = "✓ Tersimpan"
                dirtyBadge.background = UiKit.roundedBg(ctx, UiKit.COLOR_GREEN_BG, 20)
                dirtyBadge.setTextColor(UiKit.COLOR_GREEN)
            }
        }

        val highlightRunnable = Runnable {
            if (suppressWatcher) return@Runnable
            suppressWatcher = true
            try {
                editor.text?.let { SyntaxHighlighter.applyHighlight(it, lang) }
            } finally {
                suppressWatcher = false
            }
        }

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (suppressWatcher) return
                isDirty = (s?.toString() ?: "") != originalContent
                updateDirtyBadge()
                mainHandler.removeCallbacks(highlightRunnable)
                mainHandler.postDelayed(highlightRunnable, 180L)
            }
        })

        fun loadFile() {
            errHost.removeAllViews()
            editor.isEnabled = false
            dirtyBadge.text = "Memuat…"
            executor.execute {
                val res = sftpService.readTextFile(server, entry.fullPath)
                mainHandler.post {
                    when (res) {
                        is SshResult.Success -> {
                            originalContent = res.data
                            suppressWatcher = true
                            editor.setText(res.data)
                            editor.text?.let { SyntaxHighlighter.applyHighlight(it, lang) }
                            suppressWatcher = false
                            editor.isEnabled = true
                            isDirty = false
                            updateDirtyBadge()
                        }
                        is SshResult.Failure -> {
                            dirtyBadge.text = "Gagal memuat"
                            editor.setText("")
                            errHost.addView(UiKit.makeErrorCard(ctx, res.error) { loadFile() })
                        }
                    }
                }
            }
        }

        fun saveFile() {
            if (isSaving || !editor.isEnabled) return
            val newContent = editor.text.toString()
            isSaving = true
            errHost.removeAllViews()
            dirtyBadge.text = "Menyimpan…"
            executor.execute {
                val res = sftpService.writeTextFile(server, entry.fullPath, newContent)
                mainHandler.post {
                    isSaving = false
                    when (res) {
                        is SshResult.Success -> {
                            originalContent = newContent
                            isDirty = false
                            updateDirtyBadge()
                            Toast.makeText(ctx, "'${entry.name}' berhasil disimpan", Toast.LENGTH_SHORT).show()
                            onSaved()
                        }
                        is SshResult.Failure -> {
                            updateDirtyBadge()
                            errHost.addView(UiKit.makeErrorCard(ctx, res.error) { saveFile() })
                        }
                    }
                }
            }
        }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Editor: ${entry.name}")
            .setView(root)
            .setCancelable(false)
            .setNeutralButton("Muat Ulang", null)
            .setNegativeButton("Tutup", null)
            .setPositiveButton("Simpan", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                saveFile()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if (isDirty) {
                    AlertDialog.Builder(ctx)
                        .setTitle("Buang Perubahan?")
                        .setMessage("Ada perubahan belum disimpan pada '${entry.name}'. Muat ulang dari server?")
                        .setNegativeButton("Batal", null)
                        .setPositiveButton("Muat Ulang") { _, _ -> loadFile() }
                        .show()
                } else {
                    loadFile()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                if (isDirty) {
                    AlertDialog.Builder(ctx)
                        .setTitle("Perubahan Belum Disimpan")
                        .setMessage("Berkas '${entry.name}' memiliki perubahan belum disimpan. Tutup tanpa menyimpan?")
                        .setNegativeButton("Kembali", null)
                        .setPositiveButton("Tutup Tanpa Simpan") { _, _ -> dialog.dismiss() }
                        .show()
                } else {
                    dialog.dismiss()
                }
            }
            loadFile()
        }
        dialog.show()
    }
}
