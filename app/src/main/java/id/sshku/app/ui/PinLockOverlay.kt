package id.sshku.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import id.sshku.app.data.AppPreferences
import id.sshku.app.security.PinHasher

/**
 * Full-screen local PIN App Lock overlay + PIN configuration dialogs.
 * Note: Uses salted SHA-256 PIN verification (AndroidX Biometric AAR is not bundled in manual build).
 */
class PinLockOverlay(
    private val ctx: Context,
    private val prefs: AppPreferences,
    private val onUnlocked: () -> Unit
) {
    val root: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(UiKit.COLOR_BG)
        val p = UiKit.dp(ctx, 24)
        setPadding(p, p, p, p)
        isClickable = true
        isFocusable = true
        visibility = View.GONE
    }

    private val pinDots = UiKit.makeText(ctx, "○ ○ ○ ○", 26f, UiKit.COLOR_ACCENT, bold = true, mono = true).apply {
        gravity = Gravity.CENTER
    }
    private val errorLabel = UiKit.makeText(ctx, "", 12.5f, 0xFFFCA5A5.toInt()).apply {
        gravity = Gravity.CENTER
        setPadding(0, UiKit.dp(ctx, 6), 0, UiKit.dp(ctx, 12))
    }

    private val entered = StringBuilder()

    init {
        root.addView(UiKit.makeBadge(ctx, "APP LOCK • PIN LOKAL", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT))
        root.addView(
            UiKit.makeText(ctx, "SSHKU Terkunci", 22f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, UiKit.dp(ctx, 12), 0, UiKit.dp(ctx, 4))
            }
        )
        root.addView(
            UiKit.makeText(ctx, "Masukkan PIN 4–6 digit Anda untuk melanjutkan.", 13f, UiKit.COLOR_TEXT_SECONDARY).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, UiKit.dp(ctx, 16))
            }
        )
        root.addView(pinDots)
        root.addView(errorLabel)

        val pad = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("Hapus", "0", "Buka")
        )
        for (rowKeys in rows) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (k in rowKeys) {
                val bg = when (k) {
                    "Buka" -> UiKit.COLOR_ACCENT_DARK
                    "Hapus" -> UiKit.COLOR_SURFACE_ALT
                    else -> UiKit.COLOR_SURFACE
                }
                val btn = UiKit.makeButton(ctx, k, bg, Color.WHITE) { handleKey(k) }.apply {
                    layoutParams = LinearLayout.LayoutParams(UiKit.dp(ctx, 84), UiKit.dp(ctx, 54)).apply {
                        val m = UiKit.dp(ctx, 5)
                        setMargins(m, m, m, m)
                    }
                }
                row.addView(btn)
            }
            pad.addView(row)
        }
        root.addView(pad)
    }

    fun showLock() {
        entered.setLength(0)
        errorLabel.text = ""
        updateDots()
        root.visibility = View.VISIBLE
    }

    fun hideLock() {
        entered.setLength(0)
        root.visibility = View.GONE
    }

    fun isVisible(): Boolean = root.visibility == View.VISIBLE

    private fun handleKey(key: String) {
        when (key) {
            "Hapus" -> {
                if (entered.isNotEmpty()) {
                    entered.deleteCharAt(entered.length - 1)
                    errorLabel.text = ""
                    updateDots()
                }
            }
            "Buka" -> attemptUnlock()
            else -> {
                if (entered.length < 6) {
                    entered.append(key)
                    errorLabel.text = ""
                    updateDots()
                    if (entered.length >= 4 && prefs.verifyPin(entered.toString())) {
                        hideLock()
                        onUnlocked()
                    }
                }
            }
        }
    }

    private fun attemptUnlock() {
        val pin = entered.toString()
        if (pin.length < 4) {
            errorLabel.text = "PIN minimal 4 digit"
            return
        }
        if (prefs.verifyPin(pin)) {
            hideLock()
            onUnlocked()
        } else {
            entered.setLength(0)
            updateDots()
            errorLabel.text = "PIN salah. Coba lagi."
        }
    }

    private fun updateDots() {
        val slots = maxOf(4, entered.length)
        pinDots.text = (0 until slots).joinToString(" ") { idx ->
            if (idx < entered.length) "●" else "○"
        }
    }

    companion object {
        fun showSetPinDialog(ctx: Context, prefs: AppPreferences, onChanged: () -> Unit) {
            val isEditing = prefs.isPinEnabled()
            val curInput = UiKit.makeInput(ctx, "PIN saat ini").apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                filters = arrayOf(InputFilter.LengthFilter(6))
            }
            val newInput = UiKit.makeInput(ctx, "PIN baru (4–6 digit)").apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                filters = arrayOf(InputFilter.LengthFilter(6))
            }
            val confirmInput = UiKit.makeInput(ctx, "Ulangi PIN baru").apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                filters = arrayOf(InputFilter.LengthFilter(6))
            }

            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                val p = UiKit.dp(ctx, 16)
                setPadding(p, p, p, p)
                if (isEditing) {
                    addView(UiKit.makeText(ctx, "PIN Saat Ini", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
                    addView(curInput, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
                }
                addView(UiKit.makeText(ctx, "PIN Baru (4–6 angka)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
                addView(newInput, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
                addView(UiKit.makeText(ctx, "Konfirmasi PIN Baru", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
                addView(confirmInput, UiKit.lpMatchWrap())
            }

            val dialog = AlertDialog.Builder(ctx)
                .setTitle(if (isEditing) "Ubah PIN App Lock" else "Aktifkan PIN App Lock")
                .setView(box)
                .setNegativeButton("Batal", null)
                .setPositiveButton("Simpan PIN", null)
                .create()

            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (isEditing && !prefs.verifyPin(curInput.text.toString())) {
                        curInput.error = "PIN saat ini salah"
                        return@setOnClickListener
                    }
                    val pin1 = newInput.text.toString()
                    val pin2 = confirmInput.text.toString()
                    if (!PinHasher.isValidPin(pin1)) {
                        newInput.error = "PIN harus 4–6 angka"
                        return@setOnClickListener
                    }
                    if (pin1 != pin2) {
                        confirmInput.error = "Konfirmasi PIN tidak cocok"
                        return@setOnClickListener
                    }
                    prefs.setPin(pin1)
                    Toast.makeText(ctx, "PIN App Lock tersimpan (SHA-256 + salt)", Toast.LENGTH_SHORT).show()
                    onChanged()
                    dialog.dismiss()
                }
            }
            dialog.show()
        }

        fun showDisablePinDialog(ctx: Context, prefs: AppPreferences, onChanged: () -> Unit) {
            val curInput = UiKit.makeInput(ctx, "Masukkan PIN saat ini").apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                filters = arrayOf(InputFilter.LengthFilter(6))
            }
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                val p = UiKit.dp(ctx, 16)
                setPadding(p, p, p, p)
                addView(UiKit.makeText(ctx, "Verifikasi PIN saat ini untuk menonaktifkan App Lock:", 12.5f, UiKit.COLOR_TEXT_SECONDARY))
                UiKit.addSpacer(this, ctx, heightDp = 8)
                addView(curInput, UiKit.lpMatchWrap())
            }
            val dialog = AlertDialog.Builder(ctx)
                .setTitle("Nonaktifkan App Lock")
                .setView(box)
                .setNegativeButton("Batal", null)
                .setPositiveButton("Nonaktifkan", null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (!prefs.verifyPin(curInput.text.toString())) {
                        curInput.error = "PIN salah"
                        return@setOnClickListener
                    }
                    prefs.disablePin()
                    Toast.makeText(ctx, "App Lock dinonaktifkan", Toast.LENGTH_SHORT).show()
                    onChanged()
                    dialog.dismiss()
                }
            }
            dialog.show()
        }
    }
}
