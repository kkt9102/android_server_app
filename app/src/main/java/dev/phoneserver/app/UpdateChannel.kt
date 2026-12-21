package dev.phoneserver.app

import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import java.net.URL
import java.util.concurrent.Executor
import javax.net.ssl.HttpsURLConnection

internal data class PublishedApp(val version: String, val preview: Boolean, val file: String)

internal object GithubReleases {
    private const val repository = "kkt9102/android_server_app"
    const val page = "https://github.com/$repository/releases"
    private val format = Regex("""(0|[1-9][0-9]{0,7})\.(0|[1-9][0-9]{0,7})\.(0|[1-9][0-9]{0,7})""")
    private fun parts(value: String) = format.matchEntire(value)?.groupValues?.drop(1)?.map { it.toInt() }
    fun newer(candidate: String, installed: String): Boolean {
        val a = parts(candidate) ?: return false
        val b = parts(installed) ?: return false
        return a.indices.firstOrNull { a[it] != b[it] }?.let { a[it] > b[it] } ?: false
    }
    fun match(pkg: String, tag: String, preview: Boolean, assets: Set<String>): PublishedApp? {
        if (!tag.startsWith('v')) return null
        val version = tag.drop(1)
        if (parts(version) == null) return null
        val prefix = when (pkg) {
            "dev.phoneserver.app" -> "phone-server"
            "dev.phoneserver.app.continuity" -> "phone-server-24-continuity"
            else -> return null
        }
        val name = "$prefix-$version-arm64.apk"
        return if (name in assets) PublishedApp(version, preview, name) else null
    }
    // Build the download URL ourselves. Never follow a URL supplied by release notes.
    fun download(app: PublishedApp) = "$page/download/v${app.version}/${app.file}"

    fun latest(pkg: String): PublishedApp? {
        val url = URL("https://api.github.com/repos/$repository/releases?per_page=30")
        val http = url.openConnection() as HttpsURLConnection
        val data = try {
            http.connectTimeout = 8000
            http.readTimeout = 12000
            http.instanceFollowRedirects = false
            http.setRequestProperty("Accept", "application/vnd.github+json")
            http.setRequestProperty("User-Agent", "PhoneServer-Update")
            check(http.responseCode == 200)
            http.inputStream.bufferedReader().use { JSONArray(it.readText()) }
        } finally { http.disconnect() }
        var best: PublishedApp? = null
        for (i in 0 until data.length()) {
            val row = data.getJSONObject(i)
            if (row.optBoolean("draft", true)) continue
            val files = row.getJSONArray("assets")
            val uploaded = mutableSetOf<String>()
            for (j in 0 until files.length()) {
                val asset = files.getJSONObject(j)
                if (asset.optString("state") == "uploaded") uploaded.add(asset.optString("name"))
            }
            val app = match(pkg, row.getString("tag_name"), row.optBoolean("prerelease"), uploaded) ?: continue
            if (best == null || newer(app.version, best.version)) best = app
        }
        return best
    }
}

internal class UpdateChannel(private val activity: MainActivity, private val worker: Executor) {
    private val pkg = activity.packageName
    val title = when (pkg) {
        "dev.phoneserver.app" -> "Re:Phone 기본판"
        "dev.phoneserver.app.continuity" -> "Re:Phone 24 전환판"
        else -> "개발용"
    }
    val notice = "버전 확인을 누르면 GitHub에서 같은 판의 공개 릴리즈와 프리릴리즈를 조회해요. 프로젝트 파일은 보내지 않아요."
    fun openReleases() {
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GithubReleases.page)))
    }
    fun check(version: String, done: (UpdateOffer) -> Unit) {
        worker.execute {
            val offer = runCatching {
                val app = GithubReleases.latest(pkg) ?: return@runCatching UpdateOffer("이 판에 맞는 공개 APK를 찾지 못했어요.")
                val label = "GitHub 최신  v${app.version}" + if (app.preview) " · 프리릴리즈" else ""
                when {
                    app.version == version -> UpdateOffer("$label\n현재 최신 버전이에요.")
                    GithubReleases.newer(app.version, version) -> UpdateOffer(
                        "$label\n브라우저에서 같은 판의 APK를 받은 뒤 Android에서 ‘업데이트’를 선택하세요. 완료 후 서버를 다시 시작하세요.",
                        "APK 받기"
                    ) { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GithubReleases.download(app)))) }
                    else -> UpdateOffer("$label\n현재 설치된 버전이 더 높아요.")
                }
            }.getOrElse { UpdateOffer("GitHub 조회에 실패했어요. 인터넷 연결을 확인하고 잠시 후 다시 시도하세요.") }
            activity.runOnUiThread { done(offer) }
        }
    }
}
