package dev.phoneserver.app

import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

object UbuntuImages {
    private fun connection(url: String): HttpsURLConnection {
        require(URL(url).protocol == "https")
        return (URL(url).openConnection() as HttpsURLConnection).apply {
            connectTimeout = 20_000; readTimeout = 60_000
            setRequestProperty("User-Agent", "PhoneServer/0.1 (Android)")
        }
    }
    private fun text(url: String): String {
        val c = connection(url)
        return try {
            check(c.responseCode == 200) { "Ubuntu 목록을 가져오지 못했어요 (HTTP ${c.responseCode})." }
            c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
    fun releases(mode: EngineMode): List<UbuntuRelease> {
        val host = if (mode == EngineMode.PROOT) "https://cdimage.ubuntu.com/ubuntu-base/releases/" else "https://cloud-images.ubuntu.com/releases/"
        val versions = Regex("href=\"(\\d{2}\\.04)/\"").findAll(text(host)).map { it.groupValues[1] }
            .filter { it.substringBefore('.').toInt() >= 22 && it.substringBefore('.').toInt() % 2 == 0 }
            .distinct().sortedDescending().take(4).toList()
        return versions.mapNotNull { version ->
            runCatching {
                val base = "$host$version/release/"
                val entries = parseChecksums(text(base+"SHA256SUMS"))
                val name = if (mode == EngineMode.PROOT) entries.keys.filter {
                    it.startsWith("ubuntu-base-$version") && it.endsWith("-base-arm64.tar.gz")
                }.sortedWith(compareBy { name -> name.substringAfter("ubuntu-base-").substringBefore("-base").split('.').last().toIntOrNull() ?: 0 }).lastOrNull()
                else "ubuntu-$version-server-cloudimg-arm64.img".takeIf { it in entries }
                name?.let { UbuntuRelease(version, it, base, entries.getValue(it)) }
            }.getOrNull()
        }.also { check(it.isNotEmpty()) { "설치 가능한 ARM64 Ubuntu 이미지를 찾지 못했어요. 네트워크를 확인하고 다시 시도해 주세요." } }
    }
    fun parseChecksums(content: String): Map<String,String> = content.lineSequence().mapNotNull { line ->
        Regex("^([a-fA-F0-9]{64})\\s+\\*?([^/\\s]+)$").matchEntire(line.trim())?.let { it.groupValues[2] to it.groupValues[1].lowercase() }
    }.toMap()

    fun download(release: UbuntuRelease, target: File, cancelled: () -> Boolean) {
        val partial = File(target.path+".part")
        val c = connection(release.baseUrl + release.fileName)
        try {
            check(c.responseCode == 200) { "이미지 다운로드 실패 (HTTP ${c.responseCode})" }
            val total = c.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            c.inputStream.use { source -> partial.outputStream().buffered().use { out ->
                val buffer = ByteArray(256*1024); var received = 0L; var previous = -1
                while (true) {
                    check(!cancelled()) { "설치를 취소했어요." }
                    val size = source.read(buffer); if (size < 0) break
                    out.write(buffer,0,size); digest.update(buffer,0,size); received += size
                    val percent = if (total > 0) (received*100/total).toInt() else -1
                    if (percent != previous) { previous = percent; ServerState.progress = percent; ServerState.changed() }
                }
            } }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual == release.sha256) { "이미지 SHA-256 검증에 실패했어요. 설치하지 않았어요." }
            check(partial.renameTo(target)) { "다운로드 파일을 저장할 수 없어요." }
        } finally { c.disconnect(); partial.delete() }
    }
}
