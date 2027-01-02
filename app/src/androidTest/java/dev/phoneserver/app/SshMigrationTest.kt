package dev.phoneserver.app

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class SshMigrationTest {
    @Test fun existingServerDoesNotChangeUntilExplicitConfirmation() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val app=inst.targetContext
        assumeTrue(app.packageName.endsWith(".isolated"))
        val file=File(app.filesDir,"server.json")
        val original=if(file.exists()) file.readBytes() else null
        val legacy="""{"mode":"PROOT","version":"24.04","port":12505,"memoryMb":2048}"""
        var activity: MainActivity?=null
        try {
            file.writeText(legacy)
            val old=requireNotNull(ServerConfig.load(app))
            assertEquals(SshAccess.LEGACY,old.access)
            assertTrue(old.migrated)
            activity=inst.startActivitySync(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val ui=inst.uiAutomation
            fun tap(label:String) {
                repeat(60) {
                    val target=ui.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.firstOrNull { it.text?.toString()==label }
                    if(target!=null && target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) {
                        inst.waitForIdleSync()
                        return
                    }
                    Thread.sleep(100)
                }
                error("버튼 확인 실패 $label")
            }
            tap("SSH 보안 설정")
            tap("이 폰에서만 사용")
            tap("취소")
            assertEquals(legacy,file.readText())
            tap("이 폰에서만 사용")
            tap("다음 시작에 적용")
            repeat(30) { if(ServerConfig.load(app)?.access!=SshAccess.LOCAL) Thread.sleep(100) }
            assertEquals(old.copy(access=SshAccess.LOCAL),ServerConfig.load(app))
            tap("이전 설치의 SSH 설정 복원")
            tap("다음 시작에 적용")
            repeat(30) { if(ServerConfig.load(app)?.access!=SshAccess.LEGACY) Thread.sleep(100) }
            assertEquals(old,ServerConfig.load(app))
        } finally {
            activity?.let { a -> inst.runOnMainSync { a.finish() } }
            if(original==null) file.delete() else file.writeBytes(original)
        }
    }
}
