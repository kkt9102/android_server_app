package dev.phoneserver.app

import android.content.Intent
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Run only on the disposable package after FullInstallTest. Never touch the production guest. */
@RunWith(AndroidJUnit4::class)
class RecoveryDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext
    private fun waitFor(label: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 65000
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < deadline) { label }
            SystemClock.sleep(250)
        }
    }
    private fun command(value: String) {
        context.startForegroundService(Intent(context, ServerService::class.java).setAction(value))
    }
    @Test fun recoverIsolatedGuest() {
        assumeTrue(context.packageName == "dev.phoneserver.app.isolated")
        val stage = InstrumentationRegistry.getArguments().getString("recovery")
        assumeTrue(stage == "cycle" || stage == "start")
        val config = checkNotNull(ServerConfig.load(context))
        check(config.port == 18022 && config.mode == EngineMode.PROOT)
        val activity = inst.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val engine = Engine(context)
        waitFor("서비스 연결") { ServerState.remoteLog != null }
        command("ENABLE")
        command("START")
        waitFor("SSH 시작") { ServerState.uptimeMode && ServerState.sshReady && engine.sshReady(config.port) }
        val pid = ServerState.enginePid
        check(pid > 1 && Os.stat("/proc/$pid").st_uid == Os.getuid())
        check(File("/proc/$pid/comm").readText().trim() == "libproot.so")
        inst.runOnMainSync {
            val buttons = ArrayList<android.view.View>()
            activity.window.decorView.findViewsWithText(buttons, "터미널 열기", android.view.View.FIND_VIEWS_WITH_TEXT)
            assertTrue(buttons.single().performClick())
        }
        waitFor("WebView 터미널 연결") { ServerState.shellPid > 0 }
        assertTrue(engine.sshReady(config.port))
        if (stage == "start") return

        check(File("/proc/$pid/stat").readText().substringAfterLast(") ").split(" ")[2].toInt() == pid)
        Os.kill(-pid, OsConstants.SIGTERM)
        waitFor("자동 복구") {
            ServerState.enginePid > 0 && ServerState.enginePid != pid &&
                ServerState.sshReady && engine.sshReady(config.port)
        }
        assertTrue(ServerState.events.contains("재시도"))
        command("STOP")
        waitFor("수동 중지") { !ServerState.running && !ServerState.retryPending }
        SystemClock.sleep(8000)
        assertFalse(engine.sshReady(config.port))
        assertFalse(ServerState.running)
    }
}
