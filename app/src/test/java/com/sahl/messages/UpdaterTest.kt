package com.sahl.messages

import org.junit.Assert.*
import org.junit.Test

class UpdaterTest {
    private val base = "https://github.com/AliSherif1309/SahlMessages/releases/download"

    @Test fun comparesVersionsNumerically() {
        assertTrue(Updater.compareVersions("v1.9", "v1.62")!! < 0)
        assertTrue(Updater.compareVersions("v1.62", "1.62.1")!! < 0)
        assertEquals(0, Updater.compareVersions("v1.62", "1.62.0"))
        assertTrue(Updater.compareVersions("v2.0", "1.99")!! > 0)
        assertNull(Updater.compareVersions("v1.62-beta", "1.62"))
        assertNull(Updater.compareVersions("", "1.62"))
        assertNull(Updater.compareVersions("1.999999999999999999", "1.62"))
    }

    @Test fun isNewerOnlyForHigherVersions() {
        assertTrue(Updater.isNewer("v1.63", "1.62"))
        assertFalse(Updater.isNewer("v1.62", "1.62"))
        assertFalse(Updater.isNewer("v1.61", "1.62"))
        assertFalse(Updater.isNewer("garbage", "1.62"))
    }

    private fun json(tag: String = "v1.63", extra: String = "") =
        """{"tag_name":"$tag",$extra"body":"# Changes\nFaster threads","assets":[
        {"name":"other.apk","browser_download_url":"$base/$tag/other.apk"},
        {"name":"SahlMessages-$tag.apk","state":"uploaded","browser_download_url":"$base/$tag/SahlMessages-$tag.apk"}]}"""

    @Test fun parsesReleaseAndPicksExpectedAsset() {
        val r = Updater.parseRelease(json())
        assertEquals("v1.63", r.tag)
        assertEquals("$base/v1.63/SahlMessages-v1.63.apk", r.apk)
        assertEquals("Faster threads", r.notes)
        assertEquals("https://github.com/AliSherif1309/SahlMessages/releases/tag/v1.63", r.page)
    }

    @Test fun rejectsBadReleases() {
        assertThrows(Exception::class.java) { Updater.parseRelease(json(extra = "\"draft\":true,")) }
        assertThrows(Exception::class.java) { Updater.parseRelease(json(extra = "\"prerelease\":true,")) }
        assertThrows(Exception::class.java) { Updater.parseRelease(json().replace("https://github.com", "http://github.com")) }
        assertThrows(Exception::class.java) { Updater.parseRelease(json().replace("v1.63/SahlMessages", "v1.62/SahlMessages")) }
        assertThrows(Exception::class.java) { Updater.parseRelease(json("nightly")) }
        assertThrows(Exception::class.java) { Updater.parseRelease("""{"tag_name":"v1.63","assets":[]}""") }
    }

    @Test fun rejectsUnsafeAssetUrls() {
        val good = "$base/v1.63/SahlMessages-v1.63.apk"
        assertTrue(Updater.validAsset(good))
        for (bad in listOf(good.replace("https:", "http:"), good.replace("github.com", "github.com.evil.test"),
            good.replace("github.com", "user@github.com"), "$good?x=1", good.replace("v1.63/", "%2e%2e/"),
            good.replace("SahlMessages/", "SahlTasks/"))) assertFalse(bad, Updater.validAsset(bad))
    }

    @Test fun throttlesAutomaticChecks() {
        val h = 20 * 3600_000L
        assertTrue(Updater.due(h, 0))
        assertFalse(Updater.due(h, 1))
        assertTrue(Updater.due(h + 1, 1))
        assertTrue(Updater.due(10, 20))
    }
}
