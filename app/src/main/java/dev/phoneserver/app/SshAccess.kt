package dev.phoneserver.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.security.MessageDigest
import java.util.Base64

/** No setting on pre-0.1.9 installations means leave their exact launch command alone. */
enum class SshAccess(val label: String) {
    LEGACY("이전 설정 유지"), LOCAL("이 폰에서만"), VPN("VPN 주소만"), LAN("개인 네트워크 주소만");

    fun permits(ip: String): Boolean {
        val n = ip.split('.').map { it.toIntOrNull() ?: return false }
        if (n.size != 4 || n.any { it !in 0..255 } || n.joinToString(".") != ip) return false
        return when (this) {
            VPN -> n[0] == 100 && n[1] in 64..127
            LAN -> n[0] == 10 || n[0] == 172 && n[1] in 16..31 || n[0] == 192 && n[1] == 168
            else -> false
        }
    }

    fun addresses(context: Context): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.flatMap { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@flatMap emptyList()
            if (this == VPN && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                this == LAN && (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))) return@flatMap emptyList()
            cm.getLinkProperties(network)?.linkAddresses.orEmpty().mapNotNull { it.address.hostAddress }
        }.filter { permits(it) }.distinct()
    }

    companion object {
        fun saved(name: String?): SshAccess = if (name == null) LEGACY
            else entries.firstOrNull { it.name == name } ?: LOCAL
    }
}

object SshKeys {
    fun parse(input: String): String {
        val line = input.trim()
        require(line.length <= 1024 && line.none { it.isISOControl() })
        val parts = line.split(' ', limit = 3)
        require(parts.size >= 2 && parts[0] == "ssh-ed25519" && parts[1].length == 68)
        val blob = Base64.getDecoder().decode(parts[1])
        require(blob.size == 51 && blob.copyOfRange(0,19).contentEquals(
            byteArrayOf(0,0,0,11) + "ssh-ed25519".toByteArray() + byteArrayOf(0,0,0,32)))
        require(blob.drop(19).any { it.toInt() != 0 })
        return "ssh-ed25519 " + Base64.getEncoder().encodeToString(blob)
    }

    fun fingerprint(key: String): String {
        val bytes = Base64.getDecoder().decode(parse(key).substringAfter(' '))
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    fun authorized(access: SshAccess, key: String): String {
        val ranges = when(access) {
            SshAccess.VPN -> "100.64.0.0/10"
            SshAccess.LAN -> "10.0.0.0/8,172.16.0.0/12,192.168.0.0/16"
            else -> error("원격 접속 범위를 선택하세요")
        }
        return "from=\"$ranges\" " + parse(key) + "\n"
    }

    fun daemon(address: String, port: Int, test: Boolean): List<String> {
        require(address == "127.0.0.1" || SshAccess.VPN.permits(address) || SshAccess.LAN.permits(address))
        require(port in 1024..65535)
        val options = listOf("ListenAddress=$address", "AllowUsers=root", "PermitRootLogin=prohibit-password",
            "AuthenticationMethods=publickey", "PubkeyAuthentication=yes", "PasswordAuthentication=no",
            "KbdInteractiveAuthentication=no", "PermitEmptyPasswords=no", "UsePAM=no",
            "AuthorizedKeysFile=/run/rephone_keys", "MaxAuthTries=3", "MaxStartups=3:50:10",
            "LoginGraceTime=30", "DisableForwarding=yes", "PidFile=none", "StrictModes=yes",
            "Subsystem=sftp internal-sftp") +
            if (test) listOf("ForceCommand=/bin/true", "PermitTTY=no", "PermitUserRC=no") else emptyList()
        return listOf("/usr/sbin/sshd","-D","-e","-f","/dev/null","-p",port.toString(),
            "-h","/etc/ssh/ssh_host_ed25519_key") + options.flatMap { listOf("-o", it) }
    }
}

// Keep only event categories. Never persist IPs, account names, key material or raw sshd output.
class LoginEvents(private val notify: (String) -> Unit) {
    private val line = StringBuilder()
    private var failures = 0
    private var started = 0L
    fun consume(bytes: ByteArray, now: Long) {
        for (byte in bytes) {
            if(byte.toInt()!=10) {
                if(line.length<512) line.append(byte.toInt().toChar())
                continue
            }
            if(line.startsWith("Accepted publickey for ") || line.startsWith("Accepted password for ")) {
                notify(if(line.startsWith("Accepted publickey")) "SSH 공개키 로그인 성공" else "SSH 비밀번호 로그인 성공")
            } else if(line.startsWith("Failed password for ") || line.startsWith("Failed publickey for ")) {
                if(failures==0 || now-started>=60000) { failures=0; started=now }
                if(++failures==3) notify("1분 안에 SSH 인증이 3회 이상 실패했어요")
            }
            line.clear()
        }
    }
}
