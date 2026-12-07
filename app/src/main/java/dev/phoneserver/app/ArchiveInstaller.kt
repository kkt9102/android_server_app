package dev.phoneserver.app

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream

object ArchiveInstaller {
    fun safePath(root: File, name: String): File {
        require(!name.startsWith('/') && name.split('/').none { it == ".." }) { "잘못된 이미지 경로" }
        val target = File(root,name.removePrefix("./"))
        require(target.canonicalPath == root.canonicalPath || target.canonicalPath.startsWith(root.canonicalPath+"/")) { "이미지 경로가 설치 위치를 벗어났어요." }
        return target
    }
    fun extract(archive: File, root: File, cancelled: () -> Boolean) {
        root.mkdirs()
        TarArchiveInputStream(GZIPInputStream(archive.inputStream().buffered())).use { tar ->
            var count=0; var total=0L
            while (true) {
                check(!cancelled()) { "설치를 취소했어요." }
                val entry=tar.nextEntry ?: break
                val target=safePath(root,entry.name)
                check(total+entry.size <= 8L*1024*1024*1024) { "이미지 압축 해제 크기를 초과했어요." }
                if(entry.isDirectory) target.mkdirs()
                else if(entry.isSymbolicLink) {
                    target.parentFile?.mkdirs()
                    check(!target.exists() && !Files.isSymbolicLink(target.toPath())) { "중복된 이미지 링크" }
                    // Absolute links refer to the guest root; no host writes follow them.
                    Os.symlink(entry.linkName,target.path)
                } else if(entry.isLink) {
                    val source=safePath(root,entry.linkName)
                    target.parentFile?.mkdirs()
                    // SELinux can deny hard links in app data on modern Android.
                    // A private copy preserves guest semantics without host privileges.
                    check(source.isFile && !Files.isSymbolicLink(target.toPath())) { "잘못된 이미지 하드링크" }
                    source.copyTo(target,overwrite=false)
                    Os.chmod(target.path,Os.stat(source.path).st_mode and 511)
                } else if(entry.isFile) {
                    check(!Files.isSymbolicLink(target.toPath())) { "링크를 통한 파일 쓰기를 차단했어요." }
                    target.parentFile?.mkdirs()
                    target.outputStream().buffered().use { tar.copyTo(it) }
                    Os.chmod(target.path,entry.mode and 511)
                    total+=entry.size
                }
                if(++count%1000==0) { ServerState.status="Ubuntu 파일 설치 중 · ${count}개"; ServerState.changed() }
            }
        }
    }
}
