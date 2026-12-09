package dev.phoneserver.app

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ServerMaintenanceTest {
    @Test fun removalDeletesBothGuestsAndSettingsButPreservesUnrelatedFilesAndLinkTargets() {
        val parent=Files.createTempDirectory("server-removal").toFile()
        try {
            val app=parent.resolve("app").apply { mkdir() }
            val outside=parent.resolve("backup").apply { mkdir() }
            outside.resolve("important.txt").writeText("keep")
            app.resolve("ubuntu/root/program").apply { parentFile!!.mkdirs(); writeText("guest") }
            Files.createSymbolicLink(app.resolve("ubuntu/root/backup-link").toPath(),outside.toPath())
            app.resolve("vm/disk.qcow2").apply { parentFile!!.mkdirs(); writeText("guest-disk") }
            app.resolve("install-staging/partial").apply { parentFile!!.mkdirs(); writeText("partial") }
            listOf("server.json","server.json.bak","server.json.new").forEach { app.resolve(it).writeText("settings") }
            app.resolve("unrelated.txt").writeText("keep")
            val storage=ServerStorage(app)
            assertTrue(storage.hasData())
            storage.delete()
            assertFalse(storage.hasData())
            assertEquals("keep",outside.resolve("important.txt").readText())
            assertEquals("keep",app.resolve("unrelated.txt").readText())
            storage.delete() // Retrying an already completed removal is safe.
        } finally { parent.deleteRecursively() }
    }
    @Test fun guestRootSymlinkIsUnlinkedWithoutDeletingItsTarget() {
        val parent=Files.createTempDirectory("server-link").toFile()
        try {
            val app=parent.resolve("app").apply { mkdir() }
            val outside=parent.resolve("backup").apply { mkdir() }
            outside.resolve("keep.txt").writeText("keep")
            Files.createSymbolicLink(app.resolve("ubuntu").toPath(),outside.toPath())
            ServerStorage(app).delete()
            assertEquals("keep",outside.resolve("keep.txt").readText())
        } finally { parent.deleteRecursively() }
    }
    @Test fun maintenanceRejectsEveryActiveRuntimeOrInstallState() {
        ServerMaintenance.requireStopped(false,false,false,false)
        for(mask in 1..15) {
            assertThrows(IllegalStateException::class.java) {
                ServerMaintenance.requireStopped(mask and 1!=0,mask and 2!=0,mask and 4!=0,mask and 8!=0)
            }
        }
    }
    @Test fun memoryChoicesReserveHostMemoryAndCapGuestAllocation() {
        assertEquals(listOf(1024,2048),ServerMaintenance.memoryOptions(4L*1024*1024*1024))
        assertEquals((1..8).map { it*1024 },ServerMaintenance.memoryOptions(12L*1024*1024*1024))
        assertTrue(ServerMaintenance.memoryOptions(2L*1024*1024*1024).isEmpty())
        assertTrue(ServerMaintenance.memoryOptions(0).isEmpty())
    }
    @Test fun recommendationUsesCurrentHeadroomInsteadOfPhysicalCapacity() {
        val gib=1024L*1024*1024
        val roomy=VmMemoryGuide(12*gib,6*gib)
        assertEquals(8192,roomy.maximumMb)
        assertEquals(2048,roomy.recommendedMb)
        assertEquals(1024,VmMemoryGuide(12*gib,2*gib).recommendedMb)
        assertNull(VmMemoryGuide(12*gib,gib).recommendedMb)
        assertEquals(1024,VmMemoryGuide(3*gib,6*gib).recommendedMb)
        assertNull(VmMemoryGuide(2*gib,2*gib).recommendedMb)
    }
}
