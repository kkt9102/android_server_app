package dev.phoneserver.app

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class SshAccessTest {
    private val blob = byteArrayOf(0,0,0,11) + "ssh-ed25519".toByteArray() +
        byteArrayOf(0,0,0,32) + ByteArray(32) { it.toByte() }
    private val key = "ssh-ed25519 " + Base64.getEncoder().encodeToString(blob)

    @Test fun migrationDoesNotChangePreviouslyInstalledListeners() {
        assertEquals(SshAccess.LEGACY,SshAccess.saved(null))
        assertEquals(SshAccess.LOCAL,SshAccess.saved("bad"))
        for(mode in EngineMode.entries) {
            val setting=ServerConfig(mode,"24.04",12505)
            assertEquals(SshAccess.LOCAL,setting.access)
            val old=setting.copy(access=SshAccess.LEGACY,migrated=true)
            assertEquals(old,old.copy(memoryMb=4096).copy(memoryMb=2048))
        }
    }
    @Test fun noPublicOrAmbiguousHosts() {
        listOf("0.0.0.0","127.0.0.1","100.128.0.0","172.32.0.1","10.0.0.999","10.1.1.01","8.8.8.8","::").forEach {
            assertFalse(SshAccess.LAN.permits(it) || SshAccess.VPN.permits(it))
        }
        assertTrue(SshAccess.VPN.permits("100.64.0.1"))
        assertTrue(SshAccess.LAN.permits("172.31.0.1"))
        assertFalse(SshAccess.LAN.permits("100.64.0.1"))
        assertFalse(SshAccess.VPN.permits("192.168.0.1"))
    }
    @Test fun rejectsOptionsInvalidBlobsAndAdditionalKeys() {
        assertEquals(key,SshKeys.parse("$key laptop"))
        for(input in listOf("command=id $key", "$key\n$key", "private",key.dropLast(1),"ssh-ed25519 "+"A".repeat(68))) {
            assertThrows(IllegalArgumentException::class.java) { SshKeys.parse(input) }
        }
        assertTrue(SshKeys.authorized(SshAccess.VPN,key).startsWith("from=\"100.64.0.0/10\" "))
    }
    @Test fun proofListenerHasNoShellOrForwarding() {
        val proof=SshKeys.daemon("100.80.1.1",12345,true)
        assertTrue(proof.containsAll(listOf("ForceCommand=/bin/true","PermitTTY=no","PermitUserRC=no")))
        val normal=SshKeys.daemon("100.80.1.1",12345,false)
        assertFalse(normal.any { it.startsWith("ForceCommand") })
        for(args in listOf(proof,normal)) assertTrue(args.containsAll(listOf(
            "DisableForwarding=yes","MaxAuthTries=3","PasswordAuthentication=no","AuthenticationMethods=publickey",
            "KbdInteractiveAuthentication=no","PermitRootLogin=prohibit-password","ListenAddress=100.80.1.1")))
        assertThrows(IllegalArgumentException::class.java) { SshKeys.daemon("0.0.0.0",8022,false) }
    }
    @Test fun loginEventsNeverExposeRawConnectionDetails() {
        val messages=mutableListOf<String>()
        val events=LoginEvents { messages.add(it) }
        repeat(6) { events.consume("Failed password for user from host\r\n".toByteArray(),100L) }
        events.consume("Accepted pub".toByteArray(),101L)
        events.consume("lickey for user from host\n".toByteArray(),102L)
        assertEquals(listOf("1분 안에 SSH 인증이 3회 이상 실패했어요","SSH 공개키 로그인 성공"),messages)
    }
}
