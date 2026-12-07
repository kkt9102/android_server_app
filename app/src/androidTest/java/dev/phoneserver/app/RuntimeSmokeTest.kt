package dev.phoneserver.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class RuntimeSmokeTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun execute(command: List<String>): Pair<Int,String> {
        val engine=Engine(context)
        val process=ProcessBuilder(command).redirectErrorStream(true).apply {
            environment().clear(); environment().putAll(engine.environment)
        }.start()
        val output=StringBuilder()
        val reader=Thread { process.inputStream.bufferedReader().use { output.append(it.readText()) } }.apply { start() }
        assertTrue("엔진 응답 시간 초과",process.waitFor(30,TimeUnit.SECONDS))
        reader.join(2000)
        return process.exitValue() to output.toString()
    }
    @Test fun qemuAndDiskToolsStartFromInstalledApk() {
        listOf("qemu-system-aarch64","qemu-img").forEach { name ->
            val result=execute(listOf(Engine(context).binary(name),"--version"))
            assertEquals(result.second,0,result.first)
            assertTrue(result.second.contains("version",ignoreCase=true))
        }
    }
    @Test fun prootCanExecuteAnAppDataFileAtModernTargetSdk() {
        val executable=File(File(context.filesDir,"runtime-smoke").apply { mkdirs() },"toybox")
        try {
            File("/system/bin/toybox").copyTo(executable,overwrite=true); executable.setExecutable(true,false)
            val result=execute(listOf(Engine(context).binary("proot"),"-0","-r","/",executable.path,"echo","proot-runtime-ok"))
            assertEquals(result.second,0,result.first)
            assertTrue(result.second.contains("proot-runtime-ok"))
        } finally { executable.delete(); executable.parentFile?.delete() }
    }
    @Test fun ptyReportsExitAndDeliversInteractiveOutput() {
        val engine=Engine(context)
        val latch=java.util.concurrent.CountDownLatch(1)
        var code=-1
        val pty=PtySession(listOf("/system/bin/sh","-c","printf pty-runtime-ok"),engine.environment,context.filesDir.path) { code=it; latch.countDown() }
        assertTrue(latch.await(10,TimeUnit.SECONDS))
        assertEquals(0,code)
        assertTrue(pty.history().flatMap { it.toList() }.toByteArray().toString(Charsets.UTF_8).contains("pty-runtime-ok"))
    }
    @Test fun realUbuntuRootfsRunsGlibcBash() {
        val archive=File(context.getExternalFilesDir(null),"ubuntu-base-test.tar.gz")
        org.junit.Assume.assumeTrue("별도로 제공한 공식 Ubuntu 테스트 이미지가 필요함",archive.isFile)
        val guest=File(context.cacheDir,"ubuntu-runtime-smoke")
        try {
            ArchiveInstaller.extract(archive,guest) { false }
            File(guest,"root").mkdirs()
            val result=execute(Engine(context).prootCommand(guest,listOf("/bin/bash","-c",". /etc/os-release; printf '%s\\n' \"\$NAME\"; id -u")))
            assertEquals(result.second,0,result.first)
            assertTrue(result.second.contains("Ubuntu"))
            assertTrue(result.second.lines().contains("0"))
        } finally { guest.deleteRecursively() }
    }
}
