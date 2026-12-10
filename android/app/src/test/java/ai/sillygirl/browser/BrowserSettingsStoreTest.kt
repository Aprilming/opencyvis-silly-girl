package ai.sillygirl.browser

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserSettingsStoreTest {

    private lateinit var store: BrowserSettingsStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("browser_settings", Context.MODE_PRIVATE).edit().clear().commit()
        store = BrowserSettingsStore(context)
    }

    @Test
    fun defaultsToMobileAndDeviceViewport() {
        assertEquals(BrowserSettingsStore.UserAgentProfile.MOBILE, store.userAgentProfile)
        assertEquals(BrowserSettingsStore.SearchEngine.BAIDU, store.searchEngine)
        assertTrue(store.searchUrlFor("hello world").startsWith("https://www.baidu.com/s?wd="))
        assertEquals(BrowserSettingsStore.MOBILE_UA, store.resolvedUserAgent())
        assertNull(store.resolvedViewportSize())
        assertFalse(store.hasCustomViewport())
    }

    @Test
    fun searchEngineSwitchesBetweenBaiduGoogleAndBing() {
        store.searchEngine = BrowserSettingsStore.SearchEngine.GOOGLE
        assertTrue(store.searchUrlFor("test").startsWith("https://www.google.com/search?q="))
        store.searchEngine = BrowserSettingsStore.SearchEngine.BING
        assertTrue(store.searchUrlFor("test").startsWith("https://www.bing.com/search?q="))
    }

    @Test
    fun homepageDefaultsToBaiduAndSupportsWenxinAndCustom() {
        assertEquals(BrowserSettingsStore.HomepageProfile.BAIDU, store.homepageProfile)
        assertEquals("https://www.baidu.com/", store.homeUrl())

        store.homepageProfile = BrowserSettingsStore.HomepageProfile.WENXIN
        assertEquals("https://wenxin.baidu.com/", store.homeUrl())

        store.customHomepage = "example.com/start"
        store.homepageProfile = BrowserSettingsStore.HomepageProfile.CUSTOM
        assertTrue(store.hasCustomHomepage())
        assertEquals("https://example.com/start", store.homeUrl())

        store.homepageProfile = BrowserSettingsStore.HomepageProfile.BAIDU
        assertFalse(store.hasCustomHomepage())
        assertEquals("https://www.baidu.com/", store.homeUrl())
    }

    @Test
    fun desktopProfileUsesDesktopUaAnd1280x800Viewport() {
        store.userAgentProfile = BrowserSettingsStore.UserAgentProfile.DESKTOP
        assertEquals(BrowserSettingsStore.DESKTOP_UA, store.resolvedUserAgent())
        val vp = store.resolvedViewportSize()
        assertEquals(1280, vp?.width)
        assertEquals(800, vp?.height)
    }

    @Test
    fun customUaFallsBackToMobileWhenBlank() {
        store.userAgentProfile = BrowserSettingsStore.UserAgentProfile.CUSTOM
        assertEquals(BrowserSettingsStore.MOBILE_UA, store.resolvedUserAgent())
        store.customUserAgent = "MyCustomUA/1.0"
        assertEquals("MyCustomUA/1.0", store.resolvedUserAgent())
    }

    @Test
    fun customViewportOverridesDefault() {
        store.setCustomViewport(1440, 900)
        assertTrue(store.hasCustomViewport())
        val vp = store.resolvedViewportSize()
        assertEquals(1440, vp?.width)
        assertEquals(900, vp?.height)
    }

    @Test
    fun mismatchDetectionWorksAcrossBreakpoint() {
        assertEquals(
            BrowserSettingsStore.MismatchKind.WIDE_VIEWPORT_WITH_MOBILE_UA,
            BrowserSettingsStore.isUaViewportMismatch(
                1024,
                BrowserSettingsStore.UserAgentProfile.MOBILE
            )
        )
        assertNull(
            BrowserSettingsStore.isUaViewportMismatch(
                390,
                BrowserSettingsStore.UserAgentProfile.MOBILE
            )
        )
        assertEquals(
            BrowserSettingsStore.MismatchKind.NARROW_VIEWPORT_WITH_DESKTOP_UA,
            BrowserSettingsStore.isUaViewportMismatch(
                430,
                BrowserSettingsStore.UserAgentProfile.DESKTOP
            )
        )
        assertNull(
            BrowserSettingsStore.isUaViewportMismatch(
                1280,
                BrowserSettingsStore.UserAgentProfile.DESKTOP
            )
        )
    }
}
