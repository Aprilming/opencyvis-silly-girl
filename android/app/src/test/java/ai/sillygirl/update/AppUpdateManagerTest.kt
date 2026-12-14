package ai.sillygirl.update

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {

    @Test
    fun isNewerVersion_handlesSemVerAndVPrefix() {
        assertTrue(AppUpdateManager.isNewerVersion("v2.1.8", "2.1.7"))
        assertTrue(AppUpdateManager.isNewerVersion("2.2.0", "2.1.7"))
        assertTrue(AppUpdateManager.isNewerVersion("V3.0.0", "2.9.9"))
        assertTrue(AppUpdateManager.isNewerVersion("2.1.7.1", "2.1.7"))

        assertFalse(AppUpdateManager.isNewerVersion("v2.1.7", "2.1.7"))
        assertFalse(AppUpdateManager.isNewerVersion("2.1.7", "2.1.7"))
        assertFalse(AppUpdateManager.isNewerVersion("v2.1.6", "2.1.7"))
        assertFalse(AppUpdateManager.isNewerVersion("v1.9.9", "2.0.0"))
    }

    @Test
    fun isNewerVersion_handlesPrereleaseTags() {
        assertTrue(AppUpdateManager.isNewerVersion("v2.2.0", "2.2.0-rc.1"))
        assertFalse(AppUpdateManager.isNewerVersion("v2.2.0-rc.1", "2.2.0"))
        assertTrue(AppUpdateManager.isNewerVersion("v2.2.0-rc.2", "2.2.0-rc.1"))
        assertFalse(AppUpdateManager.isNewerVersion("v2.2.0-beta.1", "2.2.0-rc.1"))
    }

    @Test
    fun parseReleaseJson_extractsMetadataAndAssets() {
        val json = JSONObject(
            """
            {
              "tag_name": "v2.2.0",
              "name": "v2.2.0",
              "body": "Bug fixes and improvements",
              "html_url": "https://github.com/Aprilming/opencyvis-silly-girl/releases/tag/v2.2.0",
              "published_at": "2026-12-10T10:00:00Z",
              "prerelease": false,
              "assets": [
                {
                  "name": "app-standard-release.apk",
                  "browser_download_url": "https://github.com/Aprilming/opencyvis-silly-girl/releases/download/v2.2.0/app-standard-release.apk",
                  "size": 12345678
                },
                {
                  "name": "app-system-release-unsigned.apk",
                  "browser_download_url": "https://github.com/Aprilming/opencyvis-silly-girl/releases/download/v2.2.0/app-system-release-unsigned.apk",
                  "size": 12340000
                }
              ]
            }
            """.trimIndent()
        )

        val info = AppUpdateManager.parseReleaseJson(json)
        assertEquals("v2.2.0", info.tagName)
        assertEquals("2.2.0", info.normalizedVersion)
        assertEquals("Bug fixes and improvements", info.body)
        assertEquals(2, info.assets.size)
        assertEquals("app-standard-release.apk", info.assets[0].name)
        assertEquals(12345678L, info.assets[0].sizeBytes)
    }

    @Test
    fun selectApkAsset_prefersMatchingFlavor() {
        val assets = listOf(
            AppUpdateManager.ReleaseAsset("checksums.txt", "https://example.com/checksums.txt", 128),
            AppUpdateManager.ReleaseAsset("app-system-release-unsigned.apk", "https://example.com/sys.apk", 100),
            AppUpdateManager.ReleaseAsset("app-standard-release.apk", "https://example.com/std.apk", 200),
        )

        val standard = AppUpdateManager.selectApkAsset(assets, isStandardFlavor = true)
        assertNotNull(standard)
        assertEquals("app-standard-release.apk", standard?.name)

        val system = AppUpdateManager.selectApkAsset(assets, isStandardFlavor = false)
        assertNotNull(system)
        assertEquals("app-system-release-unsigned.apk", system?.name)
    }

    @Test
    fun selectApkAsset_returnsNullWhenNoApkPresent() {
        val assets = listOf(
            AppUpdateManager.ReleaseAsset("source.tar.gz", "https://example.com/source.tar.gz", 500),
        )
        assertNull(AppUpdateManager.selectApkAsset(assets, isStandardFlavor = true))
    }

    @Test
    fun constants_matchExpectedUrlsAndContact() {
        assertEquals("https://github.com/Aprilming/opencyvis-silly-girl", AppUpdateManager.GITHUB_REPO_URL)
        assertEquals("7w0v0w7@gmail.com", AppUpdateManager.CONTACT_EMAIL)
        assertEquals("https://www.91kfc.vip/", AppUpdateManager.HOMEPAGE_URL)
    }

    @Test
    fun extractTagFromLatestRedirect_parsesTagAndIgnoresNonTagRedirects() {
        assertEquals(
            "v2.3.3",
            AppUpdateManager.extractTagFromLatestRedirect(
                "https://github.com/Aprilming/opencyvis-silly-girl/releases/tag/v2.3.3"
            ),
        )
        assertEquals(
            "v2.3.3-rc.1",
            AppUpdateManager.extractTagFromLatestRedirect(
                "/Aprilming/opencyvis-silly-girl/releases/tag/v2.3.3-rc.1?foo=bar"
            ),
        )
        assertNull(
            AppUpdateManager.extractTagFromLatestRedirect(
                "https://github.com/Aprilming/opencyvis-silly-girl/releases"
            )
        )
    }

    @Test
    fun parseExpandedAssetsHtml_extractsApkDownloadLinks() {
        val html = """
            <ul>
              <li><a href="/Aprilming/opencyvis-silly-girl/releases/download/v2.3.3/SillyGirl-v2.3.3-standard.apk">SillyGirl-v2.3.3-standard.apk</a></li>
              <li><a href="/Aprilming/opencyvis-silly-girl/releases/download/v2.3.3/SillyGirl-v2.3.3-standard.apk">duplicate</a></li>
              <li><a href="/Aprilming/opencyvis-silly-girl/archive/refs/tags/v2.3.3.zip">Source code</a></li>
            </ul>
        """.trimIndent()

        val assets = AppUpdateManager.parseExpandedAssetsHtml(html)
        assertEquals(1, assets.size)
        assertEquals("SillyGirl-v2.3.3-standard.apk", assets[0].name)
        assertEquals(
            "https://github.com/Aprilming/opencyvis-silly-girl/releases/download/v2.3.3/SillyGirl-v2.3.3-standard.apk",
            assets[0].downloadUrl,
        )
    }
}
