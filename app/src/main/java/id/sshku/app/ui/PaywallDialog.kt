package id.sshku.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import id.sshku.app.data.AppPreferences
import id.sshku.app.model.Tier

/**
 * Paywall UI showing Pro ($3.99/bln) and Premium ($9.99/bln) plans,
 * sandbox local purchase flow (no real Play Billing), and restore purchase.
 */
object PaywallDialog {

    fun show(
        ctx: Context,
        prefs: AppPreferences,
        highlightTier: Tier = Tier.PREMIUM,
        onTierUpdated: (Tier) -> Unit
    ) {
        val current = prefs.getTier()
        val sub = prefs.getSandboxSubscription()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
            setBackgroundColor(UiKit.COLOR_BG)
        }

        root.addView(UiKit.makeBadge(ctx, "SANDBOX BILLING LOKAL", UiKit.COLOR_AMBER_BG, UiKit.COLOR_AMBER))
        root.addView(
            UiKit.makeText(
                ctx,
                "Upgrade Paket SSHKU",
                18f,
                UiKit.COLOR_TEXT_PRIMARY,
                bold = true
            ).apply { setPadding(0, UiKit.dp(ctx, 8), 0, UiKit.dp(ctx, 4)) }
        )
        root.addView(
            UiKit.makeText(
                ctx,
                "Mode simulasi pembelian lokal (tanpa Google Play Billing nyata). Tidak ada transaksi uang riil.",
                12f,
                UiKit.COLOR_TEXT_SECONDARY
            ).apply { setPadding(0, 0, 0, UiKit.dp(ctx, 12)) }
        )

        var dialogRef: AlertDialog? = null

        fun buildPlanCard(
            tier: Tier,
            bullets: List<String>,
            accent: Int,
            btnBg: Int
        ): LinearLayout {
            val isHighlighted = tier == highlightTier
            val isOwned = current.isAtLeast(tier)
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = UiKit.roundedBg(
                    ctx,
                    UiKit.COLOR_SURFACE,
                    12,
                    if (isHighlighted || current == tier) accent else UiKit.COLOR_BORDER,
                    if (isHighlighted || current == tier) 2 else 1
                )
                val p = UiKit.dp(ctx, 14)
                setPadding(p, p, p, p)
            }

            val top = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(
                UiKit.makeText(ctx, "SSHKU ${tier.label}", 16f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                    layoutParams = UiKit.lpWeight(1f, horizontal = true)
                }
            )
            top.addView(UiKit.makeBadge(ctx, tier.priceLabel, btnBg, Color.WHITE))
            card.addView(top)

            for (b in bullets) {
                card.addView(
                    UiKit.makeText(ctx, "• $b", 12.5f, UiKit.COLOR_TEXT_SECONDARY).apply {
                        setPadding(0, UiKit.dp(ctx, 4), 0, 0)
                    }
                )
            }

            UiKit.addSpacer(card, ctx, heightDp = 10)
            if (current == tier) {
                card.addView(UiKit.makeBadge(ctx, "Paket Aktif Saat Ini", UiKit.COLOR_GREEN_BG, UiKit.COLOR_GREEN))
            } else {
                val btnLabel = if (isOwned) {
                    "Gunakan ${tier.label} (Sandbox)"
                } else {
                    "Aktifkan ${tier.label} • ${tier.priceLabel} (Sandbox)"
                }
                card.addView(
                    UiKit.makeButton(ctx, btnLabel, btnBg, Color.WHITE) {
                        confirmSandboxPurchase(ctx, prefs, tier) { newTier ->
                            onTierUpdated(newTier)
                            dialogRef?.dismiss()
                        }
                    }
                )
            }
            return card
        }

        val proCard = buildPlanCard(
            tier = Tier.PRO,
            bullets = listOf(
                "Docker Images (daftar, pull, hapus terkonfirmasi)",
                "Docker Volumes (daftar & inspeksi) + Container Exec",
                "SFTP penuh semua server tanpa batas kedalaman",
                "Antrean transfer SFTP (pause/resume/cancel, resume offset)",
                "Bulk select + bulk download, bookmark, chmod visual, disk usage, copy/move"
            ),
            accent = UiKit.COLOR_ACCENT,
            btnBg = UiKit.COLOR_ACCENT_DARK
        )
        root.addView(proCard, UiKit.lpMatchWrap(bottomDp = 10, ctx = ctx))

        val premiumCard = buildPlanCard(
            tier = Tier.PREMIUM,
            bullets = listOf(
                "Semua fitur Pro terbuka penuh",
                "Docker Live Stats CPU/RAM (auto-pause saat di latar)",
                "Docker Compose (deteksi project, up/down/restart terkonfirmasi)",
                "Container Creation Wizard + Formulas 1-ketuk",
                "Editor Teks SFTP dengan syntax highlighting (yaml/json/env/sh)",
                "AI Agent Terminal BYOK (OpenAI / Gemini / Claude) + preview & blocklist"
            ),
            accent = UiKit.COLOR_PURPLE,
            btnBg = UiKit.COLOR_PURPLE_BG
        )
        root.addView(premiumCard, UiKit.lpMatchWrap(bottomDp = 12, ctx = ctx))

        if (sub.receiptId.isNotBlank()) {
            root.addView(
                UiKit.makeText(
                    ctx,
                    "Struk sandbox terakhir: ${sub.receiptId} (${sub.purchasedTier.label})",
                    11f,
                    UiKit.COLOR_TEXT_SECONDARY,
                    mono = true
                ).apply { setPadding(0, 0, 0, UiKit.dp(ctx, 8)) }
            )
        }

        val restoreRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        restoreRow.addView(
            UiKit.makeButton(ctx, "Restore Pembelian (Sandbox)", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                val restored = prefs.restoreSandboxPurchase()
                if (restored != null) {
                    Toast.makeText(ctx, "Pembelian sandbox dipulihkan: ${restored.label}", Toast.LENGTH_LONG).show()
                    onTierUpdated(restored)
                    dialogRef?.dismiss()
                } else {
                    Toast.makeText(ctx, "Belum ada riwayat pembelian sandbox tersimpan.", Toast.LENGTH_LONG).show()
                }
            }
        )
        root.addView(restoreRow)

        val scroll = ScrollView(ctx).apply { addView(root) }
        dialogRef = AlertDialog.Builder(ctx)
            .setView(scroll)
            .setNegativeButton("Tutup", null)
            .create()
        dialogRef.show()
    }

    private fun confirmSandboxPurchase(
        ctx: Context,
        prefs: AppPreferences,
        tier: Tier,
        onDone: (Tier) -> Unit
    ) {
        AlertDialog.Builder(ctx)
            .setTitle("Konfirmasi Pembelian Sandbox")
            .setMessage(
                "Simulasikan langganan SSHKU ${tier.label} (${tier.priceLabel}) secara lokal?\n\n" +
                    "Ini adalah billing sandbox lokal untuk pengujian fitur — tidak ada tagihan Play Store nyata."
            )
            .setNegativeButton("Batal", null)
            .setPositiveButton("Aktifkan Sekarang") { _, _ ->
                val receipt = prefs.purchaseSandboxTier(tier)
                Toast.makeText(
                    ctx,
                    "SSHKU ${tier.label} aktif (Sandbox #${receipt.receiptId})",
                    Toast.LENGTH_LONG
                ).show()
                onDone(tier)
            }
            .show()
    }
}
