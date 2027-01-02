package dev.phoneserver.app

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes

/** Deletes only guest-owned paths; never follows guest symlinks into Android storage. */
class ServerStorage(private val directory: File) {
    private val data = listOf("managed-ssh.pub", "ubuntu", "vm", "firmware", "install-staging", "tmp", "etc", "qmp.sock")
    private val settings = listOf("server.json.bak", "server.json.new", "server.json")
    fun hasData() = (data + settings).any { Files.exists(File(directory,it).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
    fun delete() {
        // Keep the config until data deletion succeeds so a failed deletion can be retried.
        (data + settings).forEach { name ->
            val path = File(directory,name).toPath()
            if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.delete(file); return FileVisitResult.CONTINUE
                    }
                    override fun postVisitDirectory(dir: Path, error: java.io.IOException?): FileVisitResult {
                        if (error != null) throw error
                        Files.delete(dir); return FileVisitResult.CONTINUE
                    }
                })
            }
        }
    }
}

object ServerMaintenance {
    fun requireStopped(busy: Boolean, running: Boolean, serverAlive: Boolean, terminalAlive: Boolean) {
        check(!busy && !running && !serverAlive && !terminalAlive) { "먼저 서버를 안전하게 중지하고 작업이 끝날 때까지 기다려 주세요." }
    }
    fun memoryOptions(totalBytes: Long): List<Int> {
        val maximum = ((totalBytes / 1048576 - 2048) / 1024).toInt().coerceIn(0,8)
        return (1..maximum).map { it * 1024 }
    }
}

/** Physical capacity is a configuration ceiling, not a promise of free memory. */
data class VmMemoryGuide(val totalBytes: Long, val availableBytes: Long) {
    val options = ServerMaintenance.memoryOptions(totalBytes)
    val maximumMb = options.lastOrNull() ?: 0
    // A conservative starting point: at most 2GiB, with 1GiB of current headroom.
    val recommendedMb = options.lastOrNull { it <= 2048 && (it + 1024L) * 1048576 <= availableBytes }
}
