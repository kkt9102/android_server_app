package dev.phoneserver.app

import android.content.Context
import android.net.ConnectivityManager
import org.apache.commons.codec.digest.Sha2Crypt
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class Engine(private val context: Context, private val downloadImage: (UbuntuRelease,File,()->Boolean)->Unit=UbuntuImages::download) {
    private val files = context.filesDir
    private val native = context.applicationInfo.nativeLibraryDir
    private val root get() = File(files,"ubuntu")
    val environment: Map<String,String> get() = mapOf(
        "PATH" to "/system/bin", "HOME" to files.path, "TMPDIR" to File(files,"tmp").apply { mkdirs() }.path,
        "LD_LIBRARY_PATH" to native, "TERM" to "xterm-256color", "LANG" to "C.UTF-8",
        "PROOT_TMP_DIR" to File(files,"tmp").path,
        "PROOT_LOADER" to "$native/libloader.so", "PROOT_LOADER_32" to "$native/libloader32.so",
        "PROOT_NO_SECCOMP" to "1"
    )
    fun binary(name: String) = "$native/lib$name.so"

    fun prootCommand(directory: File = root, command: List<String>): List<String> = listOf(
        binary("proot"), "--kill-on-exit", "--link2symlink", "--sysvipc", "-0", "-r", directory.path,
        "-b", "/dev", "-b", "/proc", "-b", "/sys",
        "-b", File(files,"phone-metrics").apply { mkdirs() }.path + ":/mnt/phone-metrics",
        "-w", "/root",
        "/usr/bin/env", "-i", "HOME=/root", "USER=root", "LOGNAME=root", "TERM=xterm-256color",
        "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "LANG=C.UTF-8", "TMPDIR=/tmp"
    ) + command

    private fun run(command: List<String>, input: ByteArray? = null, timeoutMinutes: Long = 20) {
        val process = ProcessBuilder(command).directory(files).redirectErrorStream(true).apply {
            environment().clear(); environment().putAll(this@Engine.environment)
        }.start()
        process.outputStream.use { if(input != null) it.write(input) }
        val output = StringBuilder()
        val reader = Thread { process.inputStream.bufferedReader().useLines { lines -> lines.forEach {
            synchronized(output) { if(output.length > 6000) output.delete(0,3000); output.append(it).append('\n') }
        } } }.apply { start() }
        try {
            check(process.waitFor(timeoutMinutes,TimeUnit.MINUTES)) { "작업 시간이 초과되었어요." }
            reader.join(2000)
            check(process.exitValue()==0) { "Ubuntu 작업 실패 (${process.exitValue()})\n${synchronized(output) { output.takeLast(3000) }}" }
        } finally { if(process.isAlive) process.destroyForcibly() }
    }

    fun install(request: InstallRequest, cancelled: () -> Boolean) {
        check(ServerConfig.load(context)==null) { "이미 설치된 서버가 있어요. 기존 데이터를 덮어쓰지 않았어요." }
        val min = if(request.config.mode==EngineMode.VM) 6L else 3L
        check(files.usableSpace > min*1024*1024*1024) { "여유 공간이 ${min}GB 이상 필요해요." }
        check(File(binary(if(request.config.mode==EngineMode.VM) "qemu-system-aarch64" else "proot")).isFile) { "실행 엔진이 APK에 포함되지 않았어요." }
        val staging = File(files,"install-staging")
        // Only this app-owned, uncommitted staging folder is cleared on retry.
        if(staging.exists()) staging.deleteRecursively()
        staging.mkdirs()
        val image = File(staging,"image")
        try {
            ServerState.status="Ubuntu ${request.config.version} 다운로드 · SHA-256 검증"; ServerState.changed()
            downloadImage(request.release,image,cancelled)
            ServerState.progress=-1
            check(!cancelled()) { "설치를 취소했어요." }
            if(request.config.mode==EngineMode.PROOT) installProot(request,staging,image,cancelled)
            else installVm(request,staging,image)
            request.config.save(context)
            ServerState.status="설치 완료 · SSH 서버를 시작해 주세요"
        } finally {
            request.password.fill('\u0000')
            staging.deleteRecursively()
        }
    }

    private fun installProot(request: InstallRequest, staging: File, image: File, cancelled: () -> Boolean) {
        ServerState.status="Ubuntu 압축 해제 중"; ServerState.changed()
        val guest=File(staging,"ubuntu")
        ArchiveInstaller.extract(image,guest,cancelled)
        File(guest,"root").mkdirs(); File(guest,"tmp").mkdirs(); File(guest,"run/sshd").mkdirs()
        val groupFile=File(guest,"etc/group")
        val existingGroups=groupFile.readLines().mapNotNull { it.split(':').getOrNull(2)?.toIntOrNull() }.toSet()
        val inheritedGroups=runCatching { File("/proc/self/status").readLines().first { it.startsWith("Groups:") }.substringAfter(':').trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() } }.getOrDefault(emptyList())
        inheritedGroups.filter { it !in existingGroups }.forEach { gid -> groupFile.appendText("android_$gid:x:$gid:root\n") }
        val resolv=File(guest,"etc/resolv.conf"); resolv.delete()
        val cm=context.getSystemService(ConnectivityManager::class.java)
        val dns=cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress }.filter { ':' !in it }
        check(dns.isNotEmpty()) { "사용 가능한 IPv4 DNS가 없어요. Wi-Fi 연결을 확인해 주세요." }
        resolv.writeText(dns.joinToString("\n",postfix="\n") { "nameserver $it" })
        File(guest,"usr/sbin/policy-rc.d").apply { writeText("#!/bin/sh\nexit 101\n"); setExecutable(true,false) }
        ServerState.status="OpenSSH 설치 중 · 최초 설치는 시간이 걸릴 수 있어요"; ServerState.changed()
        run(prootCommand(guest,listOf("/bin/sh","-c", "export DEBIAN_FRONTEND=noninteractive; apt-get -o APT::Sandbox::User=root update && apt-get -o APT::Sandbox::User=root install -y --no-install-recommends openssh-server ca-certificates && ssh-keygen -A")))
        ServerState.status="root 비밀번호와 SSH 설정 중"; ServerState.changed()
        val secret=("root:"+String(request.password)+"\n").toByteArray(StandardCharsets.UTF_8)
        try { run(prootCommand(guest,listOf("/usr/sbin/chpasswd")),secret,2) } finally { secret.fill(0) }
        File(guest,"etc/ssh/sshd_config").writeText("""
            Port ${request.config.port}
            ListenAddress 0.0.0.0
            HostKey /etc/ssh/ssh_host_ed25519_key
            HostKey /etc/ssh/ssh_host_rsa_key
            PermitRootLogin yes
            PasswordAuthentication yes
            PermitEmptyPasswords no
            KbdInteractiveAuthentication no
            UsePAM no
            StrictModes no
            PidFile /run/sshd.pid
            Subsystem sftp internal-sftp
        """.trimIndent()+"\n")
        run(prootCommand(guest,listOf("/usr/sbin/sshd","-t")),timeoutMinutes=2)
        check(!root.exists()) { "Ubuntu 디렉터리가 이미 존재해요. 기존 데이터를 보존했어요." }
        check(guest.renameTo(root)) { "Ubuntu 설치를 저장할 수 없어요." }
    }

    private fun installVm(request: InstallRequest, staging: File, image: File) {
        ServerState.status="가상 디스크·계정 초기화 설정 중"; ServerState.changed()
        copyFirmware()
        val vm=File(files,"vm")
        check(!vm.exists()) { "기존 가상 디스크가 있어요. 덮어쓰지 않았어요." }
        run(listOf(binary("qemu-img"),"resize",image.path,"12G"),timeoutMinutes=2)
        val bytes=String(request.password).toByteArray(StandardCharsets.UTF_8)
        val hash=try { Sha2Crypt.sha512Crypt(bytes) } finally { bytes.fill(0) }
        val seed=File(staging,"seed.iso")
        SeedIso.write(seed,"""
            #cloud-config
            hostname: phoneserver
            disable_root: false
            ssh_pwauth: true
            users:
              - name: root
                lock_passwd: false
                hashed_passwd: '$hash'
                shell: /bin/bash
            chpasswd:
              expire: false
            write_files:
              - path: /etc/ssh/sshd_config.d/00-phoneserver.conf
                permissions: '0600'
                content: |
                  PermitRootLogin yes
                  PasswordAuthentication yes
                  PermitEmptyPasswords no
            runcmd:
              - [systemctl, restart, ssh]
            final_message: "PhoneServer Ubuntu ready"
        """.trimIndent()+"\n", "instance-id: phoneserver-${java.util.UUID.randomUUID()}\nlocal-hostname: phoneserver\n")
        val completed=File(staging,"vm").apply { mkdirs() }
        check(image.renameTo(File(completed,"disk.qcow2")))
        check(seed.renameTo(File(completed,"seed.iso")))
        check(completed.renameTo(vm)) { "가상 디스크를 저장할 수 없어요." }
    }

    private fun copyFirmware() {
        fun copy(asset: String, dest: File) {
            val children=context.assets.list(asset).orEmpty()
            if(children.isNotEmpty()) { dest.mkdirs(); children.forEach { copy("$asset/$it",File(dest,it)) } }
            else { dest.parentFile?.mkdirs(); context.assets.open(asset).use { src -> dest.outputStream().use { src.copyTo(it) } } }
        }
        copy("firmware",File(files,"firmware"))
    }
    fun start(config: ServerConfig, onExit: (Int) -> Unit): PtySession {
        if(config.mode==EngineMode.VM) {
            val cm=context.getSystemService(ConnectivityManager::class.java)
            val dns=cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress }.filter { ':' !in it }
            File(files,"etc").mkdirs()
            File(files,"etc/resolv.conf").writeText(dns.joinToString("\n",postfix="\n") { "nameserver $it" })
        }
        val command=if(config.mode==EngineMode.PROOT) prootCommand(command=listOf("/usr/sbin/sshd","-D","-e"))
        else {
            val bios=File(files,"firmware/edk2-aarch64-code.fd")
            check(bios.exists()) { "ARM64 UEFI 펌웨어가 없어요." }
            listOf(binary("qemu-system-aarch64"),"-L",File(files,"firmware").path,
                "-machine","virt","-cpu","max","-accel","tcg,thread=multi","-smp","2","-m",config.memoryMb.toString(),
                "-bios",bios.path,"-display","none","-serial","stdio","-monitor","none",
                "-drive","if=none,file=${File(files,"vm/disk.qcow2").path},format=qcow2,id=disk0",
                "-device","virtio-blk-pci,drive=disk0",
                "-drive","if=none,file=${File(files,"vm/seed.iso").path},format=raw,readonly=on,id=seed0",
                "-device","virtio-blk-pci,drive=seed0",
                "-netdev","user,id=net0,hostfwd=tcp:0.0.0.0:${config.port}-:22",
                "-device","virtio-net-pci,netdev=net0,romfile=",
                "-object","rng-random,filename=/dev/urandom,id=rng0","-device","virtio-rng-pci,rng=rng0",
                "-qmp","unix:${File(files,"qmp.sock").path},server=on,wait=off")
        }
        return PtySession(command,environment,files.path,onExit)
    }
    fun openTerminal(onExit: (Int) -> Unit): PtySession = PtySession(prootCommand(command=listOf("/bin/bash","--login")),environment,files.path,onExit)

    fun sshReady(port: Int): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1",port),1000); s.soTimeout=1500
            s.getInputStream().bufferedReader().readLine()?.startsWith("SSH-2.0-")==true
        }
    }.getOrDefault(false)
}
