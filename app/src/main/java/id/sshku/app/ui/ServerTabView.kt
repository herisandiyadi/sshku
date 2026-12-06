package id.sshku.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Toast
import id.sshku.app.data.AppPreferences
import id.sshku.app.model.AuthType
import id.sshku.app.model.ServerConfig
import id.sshku.app.ssh.SshClientManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

class ServerTabView(
    private val ctx: Context,
    private val prefs: AppPreferences,
    private val onServersChanged: () -> Unit,
    private val onOpenTabForServer: (ServerConfig, MainTab, Boolean) -> Unit,
    private val onRequestPickPemKey: () -> Unit
) {
    val root: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 8))
    }

    private val groupChipRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val groupScroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(groupChipRow)
    }

    private val listContainer = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val listView = ListView(ctx).apply {
        divider = null
        dividerHeight = UiKit.dp(ctx, 10)
        isFastScrollEnabled = true
    }
    private val emptyHost = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
    }

    private var allServers: List<ServerConfig> = emptyList()
    private var visibleServers: List<ServerConfig> = emptyList()
    private var selectedGroupFilter: String = GROUP_ALL
    private var selectedId: String? = null

    // Callback when user picks a PEM file while Server Form dialog is open
    private var activePemTargetInput: EditText? = null

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = visibleServers.size
        override fun getItem(position: Int): ServerConfig = visibleServers[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val server = visibleServers[position]
            val globalIdx = allServers.indexOfFirst { it.id == server.id }
            val isSelected = server.id == selectedId
            val card = UiKit.makeCard(ctx, 12).apply {
                if (isSelected) {
                    background = UiKit.roundedBg(ctx, UiKit.COLOR_SURFACE, 12, UiKit.COLOR_ACCENT, 2)
                }
            }

            val topRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(
                UiKit.makeText(ctx, server.name, 16f, UiKit.COLOR_TEXT_PRIMARY, bold = true).apply {
                    layoutParams = UiKit.lpWeight(1f, horizontal = true)
                }
            )
            topRow.addView(
                UiKit.makeBadge(ctx, server.normalizedGroup(), UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT)
            )
            UiKit.addSpacer(topRow, ctx, widthDp = 4)
            val authBadge = if (server.authType == AuthType.PRIVATE_KEY) "KEY" else "PWD"
            val authBg = if (server.authType == AuthType.PRIVATE_KEY) UiKit.COLOR_PURPLE_BG else UiKit.COLOR_SURFACE_ALT
            topRow.addView(UiKit.makeBadge(ctx, authBadge, authBg, Color.WHITE))
            if (isSelected) {
                UiKit.addSpacer(topRow, ctx, widthDp = 4)
                topRow.addView(UiKit.makeBadge(ctx, "Aktif", UiKit.COLOR_ACCENT_DARK, Color.WHITE))
            }
            card.addView(topRow)

            card.addView(
                UiKit.makeText(
                    ctx,
                    "#${globalIdx + 1} • ${server.displayEndpoint()}",
                    12.5f,
                    UiKit.COLOR_TEXT_SECONDARY,
                    mono = true
                ).apply { setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 10)) }
            )

            val quickRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            quickRow.addView(
                UiKit.makeButton(ctx, "Terminal", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_ACCENT, small = true) {
                    selectAndOpen(server, MainTab.TERMINAL, openAi = false)
                }
            )
            UiKit.addSpacer(quickRow, ctx, widthDp = 5)
            quickRow.addView(
                UiKit.makeButton(ctx, "AI Agent", UiKit.COLOR_PURPLE_BG, UiKit.COLOR_PURPLE, small = true) {
                    selectAndOpen(server, MainTab.TERMINAL, openAi = true)
                }
            )
            UiKit.addSpacer(quickRow, ctx, widthDp = 5)
            quickRow.addView(
                UiKit.makeButton(ctx, "Docker", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_GREEN, small = true) {
                    selectAndOpen(server, MainTab.DOCKER, openAi = false)
                }
            )
            UiKit.addSpacer(quickRow, ctx, widthDp = 5)
            quickRow.addView(
                UiKit.makeButton(ctx, "SFTP", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_AMBER, small = true) {
                    selectAndOpen(server, MainTab.SFTP, openAi = false)
                }
            )
            card.addView(quickRow)

            val manageRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, UiKit.dp(ctx, 8), 0, 0)
            }
            if (!isSelected) {
                manageRow.addView(
                    UiKit.makeButton(ctx, "Jadikan Aktif", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = true) {
                        prefs.setSelectedServerId(server.id)
                        refresh()
                        onServersChanged()
                    }
                )
                UiKit.addSpacer(manageRow, ctx, widthDp = 6)
            }
            manageRow.addView(
                UiKit.makeButton(ctx, "Ubah", UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_PRIMARY, small = true) {
                    showServerFormDialog(server)
                }
            )
            UiKit.addSpacer(manageRow, ctx, widthDp = 6)
            manageRow.addView(
                UiKit.makeButton(ctx, "Hapus", UiKit.COLOR_RED_BG, 0xFFFCA5A5.toInt(), small = true) {
                    confirmDeleteServer(server)
                }
            )
            card.addView(manageRow)
            return card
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
            addView(UiKit.makeText(ctx, "Daftar Server SSH", 17f, UiKit.COLOR_TEXT_PRIMARY, bold = true))
            addView(UiKit.makeText(ctx, "Enkripsi AES-GCM Keystore • TOFU Host Key • Password & PEM Key", 11.5f, UiKit.COLOR_TEXT_SECONDARY))
        }
        header.addView(titleCol)
        header.addView(
            UiKit.makeButton(ctx, "+ Tambah", UiKit.COLOR_ACCENT_DARK, Color.WHITE, small = false) {
                showServerFormDialog(null)
            }
        )
        root.addView(header)

        root.addView(groupScroll, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))

        listView.adapter = adapter
        listContainer.addView(listView, UiKit.lpWeight(1f))
        root.addView(emptyHost, UiKit.lpMatchWrap())
        root.addView(listContainer, UiKit.lpWeight(1f))

        refresh()
    }

    fun refresh() {
        allServers = prefs.getServers()
        selectedId = prefs.getSelectedServer()?.id
        val groups = prefs.getServerGroups()
        if (selectedGroupFilter != GROUP_ALL && selectedGroupFilter !in groups) {
            selectedGroupFilter = GROUP_ALL
        }

        groupChipRow.removeAllViews()
        if (allServers.isNotEmpty()) {
            groupScroll.visibility = View.VISIBLE
            groupChipRow.addView(
                UiKit.makeChip(ctx, "Semua (${allServers.size})", selectedGroupFilter == GROUP_ALL) {
                    selectedGroupFilter = GROUP_ALL
                    refresh()
                }
            )
            UiKit.addSpacer(groupChipRow, ctx, widthDp = 6)
            for (g in groups) {
                val count = allServers.count { it.normalizedGroup() == g }
                groupChipRow.addView(
                    UiKit.makeChip(ctx, "$g ($count)", selectedGroupFilter == g) {
                        selectedGroupFilter = g
                        refresh()
                    }
                )
                UiKit.addSpacer(groupChipRow, ctx, widthDp = 6)
            }
        } else {
            groupScroll.visibility = View.GONE
        }

        visibleServers = if (selectedGroupFilter == GROUP_ALL) {
            allServers
        } else {
            allServers.filter { it.normalizedGroup() == selectedGroupFilter }
        }

        emptyHost.removeAllViews()
        if (allServers.isEmpty()) {
            emptyHost.visibility = View.VISIBLE
            listContainer.visibility = View.GONE
            emptyHost.addView(
                UiKit.makeEmptyState(
                    ctx,
                    "Belum Ada Server",
                    "Tambahkan server SSH pertama Anda (mendukung password maupun SSH Private Key PEM + grup server).",
                    "+ Tambah Server"
                ) { showServerFormDialog(null) }
            )
        } else {
            emptyHost.visibility = View.GONE
            listContainer.visibility = View.VISIBLE
            adapter.notifyDataSetChanged()
        }
    }

    private fun selectAndOpen(server: ServerConfig, tab: MainTab, openAi: Boolean) {
        prefs.setSelectedServerId(server.id)
        refresh()
        onServersChanged()
        onOpenTabForServer(server, tab, openAi)
    }

    fun handlePickedPemKeyUri(uri: Uri) {
        val target = activePemTargetInput ?: return
        try {
            val content = ctx.contentResolver.openInputStream(uri)?.use { stream ->
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).readText()
            } ?: ""
            if (content.isBlank()) {
                Toast.makeText(ctx, "Berkas kunci PEM kosong", Toast.LENGTH_LONG).show()
                return
            }
            if (content.length > 64 * 1024) {
                Toast.makeText(ctx, "Berkas terlalu besar untuk private key PEM", Toast.LENGTH_LONG).show()
                return
            }
            target.setText(content.trim())
            Toast.makeText(ctx, "Private key PEM berhasil dimuat", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(ctx, "Gagal membaca berkas private key", Toast.LENGTH_LONG).show()
        }
    }

    fun showServerFormDialog(existing: ServerConfig?) {
        val form = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiKit.dp(ctx, 16)
            setPadding(p, p, p, p)
        }

        val nameInput = UiKit.makeInput(ctx, "Contoh: VPS Produksi", existing?.name ?: "")
        val groupInput = UiKit.makeInput(ctx, "Contoh: Produksi, Staging, Home Lab", existing?.normalizedGroup() ?: ServerConfig.DEFAULT_GROUP)
        val hostInput = UiKit.makeInput(ctx, "Contoh: 192.168.1.10 atau vps.domain.id", existing?.host ?: "")
        val portInput = UiKit.makeInput(ctx, "22", (existing?.port ?: 22).toString()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val userInput = UiKit.makeInput(ctx, "Contoh: root atau ubuntu", existing?.username ?: "")

        var selectedAuthType = existing?.authType ?: AuthType.PASSWORD

        // Password section
        val passSection = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val passInput = UiKit.makeInput(ctx, "Password SSH", existing?.password ?: "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val showPwdCheck = CheckBox(ctx).apply {
            text = "Tampilkan password"
            setTextColor(UiKit.COLOR_TEXT_SECONDARY)
            setOnCheckedChangeListener { _, isChecked ->
                passInput.inputType = if (isChecked) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                passInput.setSelection(passInput.text.length)
            }
        }
        passSection.addView(UiKit.makeText(ctx, "Password * (disimpan terenkripsi AES-GCM)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
        passSection.addView(passInput, UiKit.lpMatchWrap(topDp = 4, ctx = ctx))
        passSection.addView(showPwdCheck)

        // Private Key PEM section
        val keySection = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val pemInput = UiKit.makeInput(
            ctx,
            "-----BEGIN OPENSSH PRIVATE KEY-----\n...",
            existing?.privateKeyPem ?: "",
            singleLine = false
        ).apply { minLines = 4 }
        val passphraseInput = UiKit.makeInput(ctx, "Passphrase key (opsional)", existing?.keyPassphrase ?: "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        keySection.addView(UiKit.makeText(ctx, "SSH Private Key (PEM) * (terenkripsi AES-GCM)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
        UiKit.addSpacer(keySection, ctx, heightDp = 6)
        keySection.addView(
            UiKit.makeButton(ctx, "Impor Berkas Private Key (.pem / id_ed25519)", UiKit.COLOR_PURPLE_BG, Color.WHITE, small = true) {
                activePemTargetInput = pemInput
                onRequestPickPemKey()
            },
            UiKit.lpMatchWrap(bottomDp = 6, ctx = ctx)
        )
        keySection.addView(pemInput, UiKit.lpMatchWrap(bottomDp = 8, ctx = ctx))
        keySection.addView(UiKit.makeText(ctx, "Passphrase (opsional)", 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true))
        keySection.addView(passphraseInput, UiKit.lpMatchWrap(topDp = 4, ctx = ctx))

        // Auth mode chips
        val authToggleRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun refreshAuthMode() {
            authToggleRow.removeAllViews()
            authToggleRow.addView(
                UiKit.makeChip(ctx, "Password", selectedAuthType == AuthType.PASSWORD) {
                    selectedAuthType = AuthType.PASSWORD
                    refreshAuthMode()
                }
            )
            UiKit.addSpacer(authToggleRow, ctx, widthDp = 8)
            authToggleRow.addView(
                UiKit.makeChip(ctx, "SSH Key (PEM)", selectedAuthType == AuthType.PRIVATE_KEY) {
                    selectedAuthType = AuthType.PRIVATE_KEY
                    refreshAuthMode()
                }
            )
            passSection.visibility = if (selectedAuthType == AuthType.PASSWORD) View.VISIBLE else View.GONE
            keySection.visibility = if (selectedAuthType == AuthType.PRIVATE_KEY) View.VISIBLE else View.GONE
        }

        fun addField(label: String, view: View) {
            form.addView(
                UiKit.makeText(ctx, label, 12f, UiKit.COLOR_TEXT_SECONDARY, bold = true).apply {
                    setPadding(0, UiKit.dp(ctx, 8), 0, UiKit.dp(ctx, 4))
                }
            )
            form.addView(view, UiKit.lpMatchWrap())
        }

        addField("Nama Server", nameInput)
        addField("Grup Server", groupInput)

        // Existing group quick suggestions
        val existingGroups = prefs.getServerGroups()
        if (existingGroups.isNotEmpty()) {
            val suggRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (g in existingGroups) {
                suggRow.addView(
                    UiKit.makeButton(ctx, g, UiKit.COLOR_SURFACE_ALT, UiKit.COLOR_TEXT_SECONDARY, small = true) {
                        groupInput.setText(g)
                    }
                )
                UiKit.addSpacer(suggRow, ctx, widthDp = 6)
            }
            form.addView(HorizontalScrollView(ctx).apply {
                setPadding(0, UiKit.dp(ctx, 4), 0, 0)
                addView(suggRow)
            })
        }

        addField("Host / IP *", hostInput)
        addField("Port *", portInput)
        addField("Username *", userInput)
        addField("Metode Autentikasi", authToggleRow)
        UiKit.addSpacer(form, ctx, heightDp = 8)
        form.addView(passSection, UiKit.lpMatchWrap())
        form.addView(keySection, UiKit.lpMatchWrap())
        refreshAuthMode()

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(if (existing == null) "Tambah Server" else "Ubah Server")
            .setView(ScrollView(ctx).apply { addView(form) })
            .setNegativeButton("Batal", null)
            .setPositiveButton("Simpan", null)
            .create()

        dialog.setOnDismissListener { activePemTargetInput = null }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val host = hostInput.text.toString().trim()
                val port = portInput.text.toString().trim().toIntOrNull()
                val username = userInput.text.toString().trim()
                val name = nameInput.text.toString().trim().ifBlank { host }
                val group = groupInput.text.toString().trim().ifBlank { ServerConfig.DEFAULT_GROUP }

                if (host.isEmpty()) {
                    hostInput.error = "Host wajib diisi"
                    return@setOnClickListener
                }
                if (port == null || port !in 1..65535) {
                    portInput.error = "Port harus 1–65535"
                    return@setOnClickListener
                }
                if (username.isEmpty()) {
                    userInput.error = "Username wajib diisi"
                    return@setOnClickListener
                }

                val password = passInput.text.toString()
                val pem = pemInput.text.toString().trim()
                val passphrase = passphraseInput.text.toString()

                if (selectedAuthType == AuthType.PASSWORD && password.isEmpty()) {
                    passInput.error = "Password wajib diisi"
                    return@setOnClickListener
                }
                if (selectedAuthType == AuthType.PRIVATE_KEY && !SshClientManager.isValidPemPrivateKey(pem)) {
                    pemInput.error = "Format private key PEM tidak valid (harus memuat BEGIN ... PRIVATE KEY)"
                    return@setOnClickListener
                }

                prefs.saveServer(
                    ServerConfig(
                        id = existing?.id ?: "",
                        name = name,
                        host = host,
                        port = port,
                        username = username,
                        password = if (selectedAuthType == AuthType.PASSWORD) password else "",
                        groupName = group,
                        authType = selectedAuthType,
                        privateKeyPem = if (selectedAuthType == AuthType.PRIVATE_KEY) pem else "",
                        keyPassphrase = if (selectedAuthType == AuthType.PRIVATE_KEY) passphrase else ""
                    )
                )
                refresh()
                onServersChanged()
                Toast.makeText(
                    ctx,
                    if (existing == null) "Server '$name' ditambahkan (terenkripsi)" else "Server '$name' diperbarui",
                    Toast.LENGTH_SHORT
                ).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun confirmDeleteServer(server: ServerConfig) {
        AlertDialog.Builder(ctx)
            .setTitle("Hapus Server?")
            .setMessage("Hapus server '${server.name}' (${server.displayEndpoint()}) dari daftar lokal?")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ ->
                prefs.deleteServer(server.id)
                refresh()
                onServersChanged()
                Toast.makeText(ctx, "Server '${server.name}' dihapus", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    companion object {
        private const val GROUP_ALL = "__ALL__"
    }
}
