package dev.phoneserver.app

import android.os.SystemClock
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
        check(context.packageName.endsWith(".isolated"))
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(),1)
        val pair=java.security.KeyPairGenerator.getInstance("Ed25519","BC").generateKeyPair()
        val raw=pair.public.encoded.takeLast(32).toByteArray()
        val blob=byteArrayOf(0,0,0,11)+"ssh-ed25519".toByteArray()+byteArrayOf(0,0,0,32)+raw
        val key="ssh-ed25519 "+java.util.Base64.getEncoder().encodeToString(blob)
        val config=ServerConfig(mode,release.version,18022,1024, publicKey=if(mode==EngineMode.VM) key else "")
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
        } else engine.install(InstallRequest(release,config,password.toCharArray())) { false }
        var exitCode: Int?=null
        val address=if(mode==EngineMode.PROOT) SshAccess.LAN.addresses(context).first() else "127.0.0.1"
        val managed=if(mode==EngineMode.PROOT) config.copy(address=address,access=SshAccess.LAN,publicKey=key) else config
        val session=engine.start(managed) { exitCode=it }
        try {
            val deadline=System.nanoTime()+TimeUnit.MINUTES.toNanos(if(mode==EngineMode.VM) 20 else 2)
            while(!engine.sshReady(config.port,address) && System.nanoTime()<deadline && session.alive) Thread.sleep(2000)
            val console={ session.history().flatMap { it.toList() }.toByteArray().toString(Charsets.UTF_8).takeLast(4000) }
            assertTrue("SSH 준비 실패 · exit=$exitCode\n${console()}",engine.sshReady(config.port,address))
            // Only on an isolated test guest. Verify password denial separately from key success.
            SSHClient().use { ssh ->
                ssh.addHostKeyVerifier(PromiscuousVerifier())
                ssh.connectTimeout=10000; ssh.timeout=20000
                ssh.connect(address,config.port)
                try {
                    ssh.authPassword("root",password)
                    fail("password authentication was accepted")
                } catch (_: net.schmizz.sshj.userauth.UserAuthException) { }
            }
            SSHClient().use { ssh ->
                ssh.addHostKeyVerifier(PromiscuousVerifier())
                ssh.connectTimeout=10_000; ssh.timeout=20_000
                ssh.connect(address,config.port)
                ssh.authPublickey("root",net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper(pair))
                if(mode==EngineMode.PROOT) {
                    // Keep this authenticated session open throughout the short-lived GUI key test.
                    val port=java.net.ServerSocket(0).use { it.localPort }
                    val proof=java.util.concurrent.FutureTask {
                        engine.verifyLogin(SshAccess.LAN,address,port,key)
                    }
                    val thread=Thread(proof).apply { start() }
                    try {
                        val waitUntil=SystemClock.elapsedRealtime()+8000
                        while(!proof.isDone && !engine.sshReady(port,address) && SystemClock.elapsedRealtime()<waitUntil) Thread.sleep(150)
                        SSHClient().use { checkClient ->
                            checkClient.addHostKeyVerifier(PromiscuousVerifier())
                            checkClient.connectTimeout=5000; checkClient.timeout=10000
                            checkClient.connect(address,port)
                            checkClient.authPublickey("root",net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper(pair))
                        }
                        assertTrue("공개키 시험 확인",proof.get(8,TimeUnit.SECONDS))
                        assertFalse("임시 포트 종료",engine.sshReady(port,address))
                        assertTrue(ssh.isConnected)
                    } finally { proof.cancel(true); thread.join(3000) }
                }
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
