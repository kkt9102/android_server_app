package dev.phoneserver.app

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class InstallSafetyTest {
    @Test fun checksumParserRejectsPathsAndMalformedDigests() {
        val hash="a".repeat(64)
        val parsed=UbuntuImages.parseChecksums("$hash *ubuntu-base-arm64.tar.gz\n$hash ../escape\nshort *bad.img\n")
        assertEquals(mapOf("ubuntu-base-arm64.tar.gz" to hash),parsed)
    }
    @Test fun archiveCannotEscapeThroughTraversalOrExistingSymlink() {
        val parent=Files.createTempDirectory("archive-safety").toFile()
        try {
            val root=parent.resolve("root").apply { mkdir() }
            assertEquals(root.resolve("usr/bin/bash"),ArchiveInstaller.safePath(root,"usr/bin/bash"))
            listOf("../outside","/etc/passwd","usr/../../outside").forEach { name ->
                assertThrows(IllegalArgumentException::class.java) { ArchiveInstaller.safePath(root,name) }
            }
            Files.createSymbolicLink(root.resolve("link").toPath(),parent.toPath())
            assertThrows(IllegalArgumentException::class.java) { ArchiveInstaller.safePath(root,"link/outside") }
        } finally { parent.deleteRecursively() }
    }
    @Test fun seedHasCidataLabelAndReadableFileExtents() {
        val dir=Files.createTempDirectory("seed-test").toFile()
        try {
            val seed=dir.resolve("seed.iso")
            val user="#cloud-config\nusers:\n  - name: root\n"
            val meta="instance-id: test\n"
            SeedIso.write(seed,user,meta)
            val bytes=seed.readBytes()
            assertEquals("CD001",String(bytes,16*2048+1,5))
            assertEquals("CIDATA",String(bytes,16*2048+40,32).trim())
            val extent=ByteBuffer.wrap(bytes,16*2048+158,4).order(ByteOrder.LITTLE_ENDIAN).int
            assertEquals(20,extent)
            var record=extent*2048
            val actual=mutableMapOf<String,String>()
            while(bytes[record].toInt()!=0) {
                val nameLength=bytes[record+32].toInt() and 255
                val name=String(bytes,record+33,nameLength)
                if(name.endsWith(";1")) {
                    val offset=ByteBuffer.wrap(bytes,record+2,4).order(ByteOrder.LITTLE_ENDIAN).int*2048
                    val size=ByteBuffer.wrap(bytes,record+10,4).order(ByteOrder.LITTLE_ENDIAN).int
                    actual[name]=String(bytes,offset,size)
                }
                record+=bytes[record].toInt() and 255
            }
            assertEquals(user,actual["USER-DATA;1"])
            assertEquals(meta,actual["META-DATA;1"])
        } finally { dir.deleteRecursively() }
    }
    @Test fun credentialsRejectLineInjectionAndPortsStayUnprivileged() {
        assertEquals(8022,Validation.port("8022"))
        listOf("22","65536","hello").forEach { assertThrows(IllegalArgumentException::class.java) { Validation.port(it) } }
        assertThrows(IllegalArgumentException::class.java) { Validation.password("long-password\nother:password") }
        assertThrows(IllegalArgumentException::class.java) { Validation.password("short") }
        Validation.password("a sufficiently long password")
    }
}
