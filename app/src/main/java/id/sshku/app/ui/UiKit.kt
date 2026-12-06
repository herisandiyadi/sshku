package id.sshku.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import id.sshku.app.model.HostKeyMismatch
import id.sshku.app.model.SshError
import id.sshku.app.model.Tier
import id.sshku.app.tier.FeatureGate

object UiKit {
    const val COLOR_BG = 0xFF0F172A.toInt()
    const val COLOR_BAR = 0xFF0B1120.toInt()
    const val COLOR_SURFACE = 0xFF1E293B.toInt()
    const val COLOR_SURFACE_ALT = 0xFF263449.toInt()
    const val COLOR_BORDER = 0xFF334155.toInt()
    const val COLOR_TEXT_PRIMARY = 0xFFF8FAFC.toInt()
    const val COLOR_TEXT_SECONDARY = 0xFF94A3B8.toInt()
    const val COLOR_ACCENT = 0xFF38BDF8.toInt()
    const val COLOR_ACCENT_DARK = 0xFF0284C7.toInt()
    const val COLOR_GREEN = 0xFF22C55E.toInt()
    const val COLOR_GREEN_BG = 0xFF14532D.toInt()
    const val COLOR_AMBER = 0xFFF59E0B.toInt()
    const val COLOR_AMBER_BG = 0xFF78350F.toInt()
    const val COLOR_RED = 0xFFEF4444.toInt()
    const val COLOR_RED_BG = 0xFF7F1D1D.toInt()
    const val COLOR_PURPLE = 0xFFC084FC.toInt()
    const val COLOR_PURPLE_BG = 0xFF4C1D95.toInt()
    const val COLOR_CONSOLE_BG = 0xFF090E1A.toInt()

    fun dp(ctx: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            ctx.resources.displayMetrics
        ).toInt()
    }

    fun roundedBg(
        ctx: Context,
        fillColor: Int,
        radiusDp: Int = 10,
        strokeColor: Int? = null,
        strokeWidthDp: Int = 1
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(fillColor)
            if (strokeColor != null) {
                setStroke(dp(ctx, strokeWidthDp), strokeColor)
            }
        }
    }

    fun makeCard(ctx: Context, paddingDp: Int = 12): LinearLayout {
        val p = dp(ctx, paddingDp)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(ctx, COLOR_SURFACE, 12, COLOR_BORDER, 1)
            setPadding(p, p, p, p)
        }
    }

    fun makeText(
        ctx: Context,
        text: String,
        sizeSp: Float = 14f,
        color: Int = COLOR_TEXT_PRIMARY,
        bold: Boolean = false,
        mono: Boolean = false
    ): TextView {
        return TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(color)
            typeface = when {
                mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                mono -> Typeface.MONOSPACE
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
        }
    }

    fun makeBadge(
        ctx: Context,
        text: String,
        bgColor: Int,
        textColor: Int = COLOR_TEXT_PRIMARY
    ): TextView {
        val h = dp(ctx, 8)
        val v = dp(ctx, 3)
        return makeText(ctx, text, 11f, textColor, bold = true).apply {
            background = roundedBg(ctx, bgColor, 20)
            setPadding(h, v, h, v)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    fun makeButton(
        ctx: Context,
        label: String,
        bgColor: Int = COLOR_ACCENT_DARK,
        textColor: Int = Color.WHITE,
        small: Boolean = false,
        onClick: () -> Unit
    ): Button {
        val h = dp(ctx, if (small) 10 else 14)
        val v = dp(ctx, if (small) 6 else 9)
        return Button(ctx).apply {
            text = label
            isAllCaps = false
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (small) 12f else 13f)
            background = roundedBg(ctx, bgColor, 8)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(h, v, h, v)
            setOnClickListener { onClick() }
        }
    }

    fun makeChip(
        ctx: Context,
        label: String,
        active: Boolean,
        onClick: () -> Unit
    ): TextView {
        val h = dp(ctx, 11)
        val v = dp(ctx, 6)
        return makeText(
            ctx,
            label,
            12f,
            if (active) Color.WHITE else COLOR_TEXT_SECONDARY,
            bold = active
        ).apply {
            background = roundedBg(
                ctx,
                if (active) COLOR_ACCENT_DARK else COLOR_SURFACE_ALT,
                18,
                if (active) COLOR_ACCENT else COLOR_BORDER,
                1
            )
            setPadding(h, v, h, v)
            setOnClickListener { onClick() }
        }
    }

    fun makeInput(
        ctx: Context,
        hint: String,
        initial: String = "",
        singleLine: Boolean = true
    ): EditText {
        val h = dp(ctx, 12)
        val v = dp(ctx, 10)
        return EditText(ctx).apply {
            this.hint = hint
            setText(initial)
            setTextColor(COLOR_TEXT_PRIMARY)
            setHintTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = roundedBg(ctx, COLOR_CONSOLE_BG, 8, COLOR_BORDER, 1)
            setPadding(h, v, h, v)
            isSingleLine = singleLine
        }
    }

    fun makeLoadingView(ctx: Context, message: String): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 20), dp(ctx, 24), dp(ctx, 20), dp(ctx, 24))
            addView(ProgressBar(ctx))
            addView(
                makeText(ctx, message, 13f, COLOR_TEXT_SECONDARY).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(ctx, 10), 0, 0)
                }
            )
        }
    }

    fun makeEmptyState(
        ctx: Context,
        title: String,
        subtitle: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ): LinearLayout {
        return makeCard(ctx, 18).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(
                makeText(ctx, title, 16f, COLOR_TEXT_PRIMARY, bold = true).apply {
                    gravity = Gravity.CENTER
                }
            )
            addView(
                makeText(ctx, subtitle, 13f, COLOR_TEXT_SECONDARY).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(ctx, 8), 0, dp(ctx, 12))
                }
            )
            if (actionLabel != null && onAction != null) {
                addView(makeButton(ctx, actionLabel, COLOR_ACCENT_DARK, onClick = onAction))
            }
        }
    }

    fun makeTierLockCard(
        ctx: Context,
        gate: FeatureGate,
        currentTier: Tier,
        onOpenPaywall: (Tier) -> Unit
    ): LinearLayout {
        val isPremium = gate.requiredTier == Tier.PREMIUM
        val accentColor = if (isPremium) COLOR_PURPLE else COLOR_ACCENT
        val badgeBg = if (isPremium) COLOR_PURPLE_BG else COLOR_ACCENT_DARK
        val badgeText = if (isPremium) "LOCKED • PREMIUM (${Tier.PREMIUM.priceLabel})" else "LOCKED • PRO (${Tier.PRO.priceLabel})"

        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(ctx, COLOR_SURFACE, 12, accentColor, 2)
            val p = dp(ctx, 16)
            setPadding(p, p, p, p)

            addView(makeBadge(ctx, badgeText, badgeBg, Color.WHITE))
            addView(
                makeText(ctx, gate.title, 16f, COLOR_TEXT_PRIMARY, bold = true).apply {
                    setPadding(0, dp(ctx, 10), 0, dp(ctx, 6))
                }
            )
            addView(makeText(ctx, gate.description, 13f, COLOR_TEXT_SECONDARY))
            addView(
                makeText(
                    ctx,
                    "Tier aktif Anda saat ini: ${currentTier.label}. Upgrade ke ${gate.requiredTier.label} (${gate.requiredTier.priceLabel}) untuk membuka fitur ini.",
                    12f,
                    COLOR_AMBER
                ).apply {
                    setPadding(0, dp(ctx, 8), 0, dp(ctx, 12))
                }
            )
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(
                    makeButton(
                        ctx,
                        "Buka ${gate.requiredTier.label} (${gate.requiredTier.priceLabel})",
                        badgeBg,
                        Color.WHITE,
                        small = false
                    ) {
                        onOpenPaywall(gate.requiredTier)
                    }
                )
            }
            addView(row)
        }
    }

    fun makeErrorCard(
        ctx: Context,
        error: SshError,
        onRetry: () -> Unit
    ): LinearLayout = makeErrorCard(ctx, error, onRetry, null)

    fun makeErrorCard(
        ctx: Context,
        error: SshError,
        onRetry: () -> Unit,
        onTrustHostKey: ((HostKeyMismatch) -> Unit)?
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(ctx, 0xFF2B1215.toInt(), 12, COLOR_RED, 1)
            val p = dp(ctx, 14)
            setPadding(p, p, p, p)

            addView(makeText(ctx, error.title, 15f, 0xFFFCA5A5.toInt(), bold = true))
            addView(
                makeText(ctx, error.cause, 13f, COLOR_TEXT_PRIMARY).apply {
                    setPadding(0, dp(ctx, 6), 0, 0)
                }
            )
            if (error.detail.isNotBlank()) {
                addView(
                    makeText(ctx, "Detail:\n${error.detail}", 11f, COLOR_TEXT_SECONDARY, mono = true).apply {
                        setPadding(0, dp(ctx, 6), 0, 0)
                    }
                )
            }
            val btnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(ctx, 12), 0, 0)
                addView(makeButton(ctx, "Coba Lagi", COLOR_RED, Color.WHITE, small = true, onClick = onRetry))
                val mismatch = error.hostKeyMismatch
                if (mismatch != null && onTrustHostKey != null) {
                    addSpacer(this, ctx, widthDp = 8)
                    addView(
                        makeButton(ctx, "Perbarui Host Key", COLOR_AMBER_BG, COLOR_AMBER, small = true) {
                            onTrustHostKey(mismatch)
                        }
                    )
                }
            }
            addView(btnRow)
        }
    }

    fun copyToClipboard(ctx: Context, label: String, text: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            Toast.makeText(ctx, "Disalin ke clipboard", Toast.LENGTH_SHORT).show()
        }
    }

    fun lpMatchWrap(topDp: Int = 0, bottomDp: Int = 0, ctx: Context? = null): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            if (ctx != null) {
                topMargin = dp(ctx, topDp)
                bottomMargin = dp(ctx, bottomDp)
            }
        }
    }

    fun lpWrapWrap(topDp: Int = 0, bottomDp: Int = 0, ctx: Context? = null): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            if (ctx != null) {
                topMargin = dp(ctx, topDp)
                bottomMargin = dp(ctx, bottomDp)
            }
        }
    }

    fun lpWeight(weight: Float = 1f, horizontal: Boolean = false): LinearLayout.LayoutParams {
        return if (horizontal) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight)
        }
    }

    fun addSpacer(parent: LinearLayout, ctx: Context, widthDp: Int = 0, heightDp: Int = 0) {
        parent.addView(
            View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(ctx, widthDp), dp(ctx, heightDp))
            }
        )
    }
}
