package dev.phoneserver.app

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ServerMaintenanceUiTest {
    @Test fun memoryChangePreservesDiskAndRemovalRequiresConfirmation() {
        // Never replace a physical phone's server. Emulator files are moved, not discarded.
        assumeTrue(Build.HARDWARE in listOf("ranchu","goldfish"))
        val inst=InstrumentationRegistry.getInstrumentation()
        val context=inst.targetContext
        assumeTrue(!ServerState.running && !ServerState.busy)
        val directory=context.filesDir
        val backup=File(context.cacheDir,"maintenance-backup-${System.nanoTime()}").apply { mkdirs() }
        val originals=directory.listFiles().orEmpty().toList()
        val moved=mutableListOf<File>()
        var activity: MainActivity?=null
        try {
            originals.forEach { check(it.renameTo(File(backup,it.name))); moved.add(it) }
            val disk=File(directory,"vm/disk.qcow2").apply { parentFile!!.mkdirs(); writeText("fixture-disk") }
            File(directory,"ubuntu/root/program").apply { parentFile!!.mkdirs(); writeText("fixture-program") }
            ServerConfig(EngineMode.VM,"24.04",8022,2048).save(context)
            activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            click("가상머신 메모리 변경")
            click("1024MB · 1GiB")
            click("취소")
            assertEquals(2048,ServerConfig.load(context)!!.memoryMb)
            click("가상머신 메모리 변경")
            click("1024MB · 1GiB")
            click("저장")
            await { ServerConfig.load(context)?.memoryMb==1024 }
            assertEquals("fixture-disk",disk.readText())
            click("Ubuntu 가상머신 완전 삭제")
            assertNotNull(node("삭제하기 전에 반드시 필요한 데이터를 외부에 백업해 주세요.",false))
            click("취소")
            assertEquals("fixture-disk",disk.readText())
            assertNotNull(ServerConfig.load(context))
            click("Ubuntu 가상머신 완전 삭제")
            click("확인 · 완전 삭제")
            await { !ServerState.busy && !ServerStorage(directory).hasData() }
            assertNull(ServerConfig.load(context))
            assertFalse(disk.exists())
            assertFalse(File(directory,"ubuntu").exists())
            await { node("다음 · Ubuntu 버전 선택",true)!=null }
        } finally {
            await { !ServerState.busy }
            activity?.let { current -> inst.runOnMainSync { current.finish() } }
            context.stopService(Intent(context,ServerService::class.java))
            if(moved.size==originals.size) ServerStorage(directory).delete()
            moved.forEach { check(File(backup,it.name).renameTo(File(directory,it.name))) }
            backup.delete()
        }
    }
    private fun node(text: String,exact: Boolean): AccessibilityNodeInfo? {
        val root=InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return null
        return root.findAccessibilityNodeInfosByText(text).firstOrNull { !exact || it.text?.toString()==text }
    }
    private fun click(text: String) {
        await { node(text,true)!=null }
        var target=node(text,true)!!
        while(!target.isClickable) target=target.parent ?: error("클릭할 수 없는 항목: $text")
        check(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
    private fun await(condition: ()->Boolean) {
        val end=SystemClock.elapsedRealtime()+15000
        while(!condition()) { check(SystemClock.elapsedRealtime()<end) { "화면 또는 작업 대기 시간 초과" }; SystemClock.sleep(100) }
    }
}
