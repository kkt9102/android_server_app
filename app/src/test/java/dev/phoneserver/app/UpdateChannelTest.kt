package dev.phoneserver.app

import org.junit.Assert.*
import org.junit.Test

class UpdateChannelTest {
    @Test fun comparesNumbersAndRejectsInvalidTags() {
        assertTrue(GithubReleases.newer("0.1.10","0.1.9"))
        assertTrue(GithubReleases.newer("1.0.0","0.9.99"))
        assertFalse(GithubReleases.newer("0.1.6","0.1.6"))
        assertFalse(GithubReleases.newer("0.1.4","0.1.6"))
        assertFalse(GithubReleases.newer("1.0.0/../x","0.1.6"))
    }
    @Test fun selectExactPackageOnly() {
        val app = "dev.phoneserver.app"
        val base = "phone-server-0.1.7-arm64.apk"
        val second = "phone-server-24-continuity-0.1.7-arm64.apk"
        val files = setOf(base,second)
        assertEquals(base,GithubReleases.match(app,"v0.1.7",false,files)?.file)
        val next = GithubReleases.match("$app.continuity","v0.1.7",true,files)!!
        assertEquals(second,next.file)
        assertTrue(GithubReleases.download(next).endsWith("/v0.1.7/$second"))
        assertNull(GithubReleases.match("$app.continuity","v0.1.7",false,setOf(base)))
        assertNull(GithubReleases.match("$app.dev","v0.1.7",false,files))
        assertNull(GithubReleases.match(app,"v0.1.7",false,setOf("phone-server-0.1.7-debug-arm64.apk")))
    }
}
