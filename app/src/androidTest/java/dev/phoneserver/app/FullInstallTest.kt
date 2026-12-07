package dev.phoneserver.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.verification.PromiscuousVerifier
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

/** Explicit opt-in, only on a fresh test device: -e fullInstall proot|vm. */
@RunWith(AndroidJUnit4::class)
class FullInstallTest {
    @Test fun installBootAndAuthenticate() {
        val args=InstrumentationRegistry.getArguments()
        val selection=args.getString("fullInstall")
        Assume.assumeTrue("대용량 설치 검증은 명시적으로 실행",selection=="proot" || selection=="vm")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val existing=ServerConfig.load(context)
        val reuse=args.getString("reuseInstalled")=="true"
        check((reuse && existing!=null) || (existing==null && !File(context.filesDir,"ubuntu").exists() && !File(context.filesDir,"vm").exists())) {
            "기존 서버 데이터가 있는 기기에서는 설치 테스트를 실행하지 않음"
        }
        val mode=if(selection=="vm") EngineMode.VM else EngineMode.PROOT
        val release=UbuntuImages.releases(mode).first { it.version=="24.04" }
        val password=UUID.randomUUID().toString()
        val config=ServerConfig(mode,release.version,18022,1024)
        val fixture=File(context.getExternalFilesDir(null),if(mode==EngineMode.VM) "ubuntu-cloud-test.img" else "ubuntu-base-test.tar.gz")
        val engine=Engine(context) { image,target,cancelled ->
            if(fixture.isFile) {
                val digest=java.security.MessageDigest.getInstance("SHA-256")
                fixture.inputStream().buffered().use { stream -> val buffer=ByteArray(262144); while(true) { val n=stream.read(buffer); if(n<0) break; digest.update(buffer,0,n) } }
                assertEquals(image.sha256,digest.digest().joinToString("") { "%02x".format(it) })
                fixture.copyTo(target)
            } else UbuntuImages.download(image,target,cancelled)
        }
        if(reuse) {
            check(mode==EngineMode.PROOT && existing?.mode==mode)
            val p=ProcessBuilder(engine.prootCommand(command=listOf("/usr/sbin/chpasswd"))).apply { environment().clear(); environment().putAll(engine.environment) }.start()
            p.outputStream.use { it.write(("root:"+password+"\n").toByteArray()) }
            assertTrue(p.waitFor(30,TimeUnit.SECONDS)); assertEquals(0,p.exitValue())
        } else engine.install(InstallRequest(release,config,password.toCharArray())) { false }
        var exitCode: Int?=null
        val session=engine.start(config) { exitCode=it }
        try {
            val deadline=System.nanoTime()+TimeUnit.MINUTES.toNanos(if(mode==EngineMode.VM) 20 else 2)
            while(!engine.sshReady(config.port) && System.nanoTime()<deadline && session.alive) Thread.sleep(2000)
            val console={ session.history().flatMap { it.toList() }.toByteArray().toString(Charsets.UTF_8).takeLast(4000) }
            assertTrue("SSH 준비 실패 · exit=$exitCode\n${console()}",engine.sshReady(config.port))
            // Test-only loopback SSH client. Production connection instructions verify the host fingerprint.
            Security.removeProvider("BC")
            Security.insertProviderAt(BouncyCastleProvider(),1)
            SSHClient().use { ssh ->
                ssh.addHostKeyVerifier(PromiscuousVerifier())
                ssh.connectTimeout=10_000; ssh.timeout=20_000
                ssh.connect("127.0.0.1",config.port)
                ssh.authPassword("root",password)
                ssh.startSession().use { channel ->
                    val command=channel.exec("printf phoneserver-e2e-ok; id -u; uname -r")
                    val output=command.inputStream.bufferedReader().readText()
                    command.join(30,TimeUnit.SECONDS)
                    assertEquals(0,command.exitStatus)
                    assertTrue(output.contains("phoneserver-e2e-ok0"))
                }
                if(mode==EngineMode.VM) {
                    ssh.startSession().use { channel -> channel.exec("poweroff"); Thread.sleep(1000) }
                }
            }
        } finally {
            if(mode==EngineMode.PROOT) session.terminate()
            val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(60)
            while(session.alive && System.nanoTime()<until) Thread.sleep(250)
            if(session.alive) session.kill()
        }
        // Keep the newly installed test server for manual UI verification; never delete a guest here.
    }
}
