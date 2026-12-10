package ai.sillygirl.browser

import android.content.Context
import android.content.SharedPreferences
import java.net.URLEncoder

/**
 * Persistent browser preferences (User Agent profile, custom UA string,
 * custom web viewport dimensions, search engine) shared between the agent's
 * `browser_use` sessions and the visible browser UI.
 */
class BrowserSettingsStore(context: Context) {

    enum class SearchEngine(val key: String, val baseUrl: String) {
        BAIDU("baidu", "https://www.baidu.com/s?wd="),
        GOOGLE("google", "https://www.google.com/search?q="),
        BING("bing", "https://www.bing.com/search?q=");

        fun searchUrl(query: String): String =
            baseUrl + URLEncoder.encode(query, "UTF-8")

        companion object {
            fun fromKey(raw: String?): SearchEngine =
                when (raw?.trim()?.lowercase()) {
                    "google" -> GOOGLE
                    "bing" -> BING
                    else -> BAIDU
                }
        }
    }

    enum class HomepageProfile(val key: String) {
        BAIDU("baidu"),
        WENXIN("wenxin"),
        CUSTOM("custom");

        companion object {
            fun fromKey(raw: String?): HomepageProfile =
                when (raw?.trim()?.lowercase()) {
                    "wenxin" -> WENXIN
                    "custom" -> CUSTOM
                    else -> BAIDU
                }
        }
    }

    enum class UserAgentProfile(val key: String) {
        MOBILE("mobile"),
        DESKTOP("desktop"),
        CUSTOM("custom");

        companion object {
            fun fromKey(raw: String?): UserAgentProfile =
                when (raw?.trim()?.lowercase()?.replace('-', '_')) {
                    "desktop", "desktop_chrome", "desktop_safari" -> DESKTOP
                    "custom" -> CUSTOM
                    else -> MOBILE
                }
        }
    }

    data class ViewportPreset(val label: String, val width: Int, val height: Int)

    data class ViewportSize(val width: Int, val height: Int)

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var searchEngine: SearchEngine
        get() = SearchEngine.fromKey(prefs.getString(KEY_SEARCH_ENGINE, SearchEngine.BAIDU.key))
        set(value) {
            prefs.edit().putString(KEY_SEARCH_ENGINE, value.key).apply()
        }

    fun searchUrlFor(query: String): String = searchEngine.searchUrl(query)

    var homepageProfile: HomepageProfile
        get() = HomepageProfile.fromKey(prefs.getString(KEY_HOMEPAGE_PROFILE, HomepageProfile.BAIDU.key))
        set(value) {
            prefs.edit().putString(KEY_HOMEPAGE_PROFILE, value.key).apply()
        }

    var customHomepage: String
        get() = prefs.getString(KEY_CUSTOM_HOMEPAGE, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_CUSTOM_HOMEPAGE, normalizeHomepageInput(value)).apply()
        }

    fun hasCustomHomepage(): Boolean = homepageProfile == HomepageProfile.CUSTOM && customHomepage.isNotBlank()

    fun homeUrl(): String = when (homepageProfile) {
        HomepageProfile.BAIDU -> HOME_BAIDU
        HomepageProfile.WENXIN -> HOME_WENXIN
        HomepageProfile.CUSTOM -> customHomepage.ifBlank { HOME_BAIDU }
    }

    private fun normalizeHomepageInput(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase()
        return when {
            lower.startsWith("http://") -> "https://" + trimmed.substring(7)
            lower.startsWith("https://") -> trimmed
            else -> "https://$trimmed"
        }
    }

    var userAgentProfile: UserAgentProfile
        get() = UserAgentProfile.fromKey(prefs.getString(KEY_UA_PROFILE, UserAgentProfile.MOBILE.key))
        set(value) {
            prefs.edit().putString(KEY_UA_PROFILE, value.key).apply()
        }

    var customUserAgent: String
        get() = prefs.getString(KEY_CUSTOM_UA, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_CUSTOM_UA, value.trim()).apply()
        }

    var customViewportWidth: Int
        get() = prefs.getInt(KEY_VIEWPORT_WIDTH, 0).coerceAtLeast(0)
        set(value) {
            prefs.edit().putInt(KEY_VIEWPORT_WIDTH, value.coerceAtLeast(0)).apply()
        }

    var customViewportHeight: Int
        get() = prefs.getInt(KEY_VIEWPORT_HEIGHT, 0).coerceAtLeast(0)
        set(value) {
            prefs.edit().putInt(KEY_VIEWPORT_HEIGHT, value.coerceAtLeast(0)).apply()
        }

    fun setCustomViewport(width: Int, height: Int) {
        prefs.edit()
            .putInt(KEY_VIEWPORT_WIDTH, width.coerceAtLeast(0))
            .putInt(KEY_VIEWPORT_HEIGHT, height.coerceAtLeast(0))
            .apply()
    }

    fun hasCustomViewport(): Boolean = customViewportWidth > 0 && customViewportHeight > 0

    fun resolvedUserAgent(profile: UserAgentProfile = userAgentProfile): String =
        when (profile) {
            UserAgentProfile.MOBILE -> MOBILE_UA
            UserAgentProfile.DESKTOP -> DESKTOP_UA
            UserAgentProfile.CUSTOM -> customUserAgent.ifBlank { MOBILE_UA }
        }

    /**
     * Returns the configured viewport size in CSS pixels, or null if using
     * the device's natural screen dimensions (default for mobile UA).
     */
    fun resolvedViewportSize(profile: UserAgentProfile = userAgentProfile): ViewportSize? {
        if (hasCustomViewport()) {
            return ViewportSize(customViewportWidth, customViewportHeight)
        }
        return when (profile) {
            UserAgentProfile.DESKTOP -> ViewportSize(DEFAULT_DESKTOP_WIDTH, DEFAULT_DESKTOP_HEIGHT)
            UserAgentProfile.MOBILE, UserAgentProfile.CUSTOM -> null
        }
    }

    companion object {
        private const val PREFS_NAME = "browser_settings"
        private const val KEY_SEARCH_ENGINE = "search_engine"
        private const val KEY_HOMEPAGE_PROFILE = "homepage_profile"
        private const val KEY_CUSTOM_HOMEPAGE = "custom_homepage"

        const val HOME_BAIDU = "https://www.baidu.com/"
        const val HOME_WENXIN = "https://wenxin.baidu.com/"
        private const val KEY_UA_PROFILE = "ua_profile"
        private const val KEY_CUSTOM_UA = "custom_ua"
        private const val KEY_VIEWPORT_WIDTH = "viewport_width"
        private const val KEY_VIEWPORT_HEIGHT = "viewport_height"

        const val DEFAULT_DESKTOP_WIDTH = 1280
        const val DEFAULT_DESKTOP_HEIGHT = 800
        const val BREAKPOINT_PX = 768

        const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

        val VIEWPORT_PRESETS: List<ViewportPreset> = listOf(
            ViewportPreset("Phone", 390, 844),
            ViewportPreset("Phone Pro", 430, 932),
            ViewportPreset("Tablet", 820, 1180),
            ViewportPreset("Laptop", 1280, 800),
            ViewportPreset("Desktop", 1440, 900),
            ViewportPreset("Full HD", 1920, 1080)
        )

        fun isUaViewportMismatch(width: Int, profile: UserAgentProfile): MismatchKind? {
            if (width <= 0) return null
            return when (profile) {
                UserAgentProfile.MOBILE, UserAgentProfile.CUSTOM ->
                    if (width >= BREAKPOINT_PX) MismatchKind.WIDE_VIEWPORT_WITH_MOBILE_UA else null
                UserAgentProfile.DESKTOP ->
                    if (width < BREAKPOINT_PX) MismatchKind.NARROW_VIEWPORT_WITH_DESKTOP_UA else null
            }
        }
    }

    enum class MismatchKind {
        WIDE_VIEWPORT_WITH_MOBILE_UA,
        NARROW_VIEWPORT_WITH_DESKTOP_UA
    }
}
