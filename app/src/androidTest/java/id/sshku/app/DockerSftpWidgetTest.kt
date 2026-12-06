@file:Suppress("DEPRECATION")

package id.sshku.app

import android.os.Handler
import android.os.Looper
import android.test.InstrumentationTestCase
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import id.sshku.app.data.AppPreferences
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.Tier
import id.sshku.app.service.DockerService
import id.sshku.app.service.SftpService
import id.sshku.app.service.SftpTransferManager
import id.sshku.app.ssh.SshClientManager
import id.sshku.app.ui.DockerTabView
import id.sshku.app.ui.SftpTabView
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertTrue
import java.util.concurrent.Executors

/**
 * Android instrumented widget tests for DockerTabView and SftpTabView.
 * Compiles cleanly against Android SDK 35 + android.test.base.jar + android.test.runner.jar.
 * Runtime execution requires an Android device or emulator (`adb shell am instrument`).
 */
class DockerSftpWidgetTest : InstrumentationTestCase() {

    private fun collectVisibleTexts(root: View): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) {
                val txt = v.text?.toString().orEmpty().trim()
                if (txt.isNotEmpty()) out.add(txt)
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walk(v.getChildAt(i))
                }
            }
        }
        walk(root)
        return out
    }

    fun testDockerTabEmptyStateAndSubTabChips() {
        val ctx = instrumentation.targetContext
        val prefs = AppPreferences(ctx)
        val ssh = SshClientManager(prefs)
        val docker = DockerService(ssh)
        val exec = Executors.newSingleThreadExecutor()
        val handler = Handler(Looper.getMainLooper())

        try {
            runTestOnUiThread {
                val tab = DockerTabView(
                    ctx = ctx,
                    prefs = prefs,
                    dockerService = docker,
                    executor = exec,
                    mainHandler = handler,
                    onNavigateToServers = {},
                    onOpenPaywall = {},
                    onTrustHostKey = { _, _ -> }
                )
                assertNotNull("DockerTabView root should inflate", tab.root)

                // Clear servers to verify empty state widget
                for (s in prefs.getServers()) prefs.deleteServer(s.id)
                tab.onTabVisible(forceReload = false)
                val texts = collectVisibleTexts(tab.root)
                assertTrue(
                    "Docker empty state should prompt user to add a server",
                    texts.any { it.contains("Belum Ada Server") }
                )

                // Add a dummy server and switch tier to Free: verify Networks (Pro) chip & route bar appear
                prefs.setTier(Tier.FREE)
                val saved = prefs.saveServer(
                    ServerConfig(
                        id = "widget-test-srv-1",
                        name = "WidgetTestSrv",
                        host = "example.invalid",
                        port = 22,
                        username = "tester"
                    )
                )
                prefs.setSelectedServerId(saved.id)
                tab.onTabVisible(forceReload = false)
                val loadedTexts = collectVisibleTexts(tab.root)
                assertTrue(
                    "Docker header should display active server name",
                    loadedTexts.any { it.contains("WidgetTestSrv") }
                )
                assertTrue(
                    "Docker sub-tabs should include Networks (Pro) chip on Free tier",
                    loadedTexts.any { it.contains("Networks (Pro)") }
                )
                assertTrue(
                    "Docker view should show connection probe route bar",
                    loadedTexts.any { it.contains("Probe") || it.contains("Jalur:") }
                )

                prefs.deleteServer(saved.id)
            }
        } finally {
            exec.shutdownNow()
        }
    }

    fun testSftpTabEmptyStateAndFreeServerTwoLockCard() {
        val ctx = instrumentation.targetContext
        val prefs = AppPreferences(ctx)
        val ssh = SshClientManager(prefs)
        val sftp = SftpService(ssh)
        val handler = Handler(Looper.getMainLooper())
        val transferMgr = SftpTransferManager(prefs, sftp, handler)
        val exec = Executors.newSingleThreadExecutor()

        try {
            runTestOnUiThread {
                val tab = SftpTabView(
                    ctx = ctx,
                    prefs = prefs,
                    sftpService = sftp,
                    transferManager = transferMgr,
                    executor = exec,
                    mainHandler = handler,
                    onNavigateToServers = {},
                    onOpenPaywall = {},
                    onServerSwitched = {},
                    onRequestFilePicker = {},
                    onTrustHostKey = { _, _ -> }
                )
                assertNotNull("SftpTabView root should inflate", tab.root)

                for (s in prefs.getServers()) prefs.deleteServer(s.id)
                tab.onTabVisible(forceReload = false)
                val emptyTexts = collectVisibleTexts(tab.root)
                assertTrue(
                    "SFTP empty state should prompt user to add a server",
                    emptyTexts.any { it.contains("Belum Ada Server") }
                )

                // Free tier on server #2 must display Pro lock card
                prefs.setTier(Tier.FREE)
                val s1 = prefs.saveServer(ServerConfig("w-s1", "SrvOne", "one.invalid", 22, "u"))
                val s2 = prefs.saveServer(ServerConfig("w-s2", "SrvTwo", "two.invalid", 22, "u"))
                prefs.setSelectedServerId(s2.id)
                tab.onTabVisible(forceReload = false)

                val lockTexts = collectVisibleTexts(tab.root)
                assertTrue(
                    "SFTP server #2 on Free tier should display Pro lock card",
                    lockTexts.any { it.contains("LOCKED • PRO") }
                )

                prefs.deleteServer(s1.id)
                prefs.deleteServer(s2.id)
            }
        } finally {
            transferMgr.shutdown()
            exec.shutdownNow()
        }
    }
}
