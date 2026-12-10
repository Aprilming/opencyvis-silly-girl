package ai.sillygirl.ui

import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import androidx.core.content.ContextCompat
import ai.sillygirl.App
import ai.sillygirl.R
import ai.sillygirl.browser.BrowserHistoryStore
import ai.sillygirl.browser.BrowserSettingsStore
import ai.sillygirl.browser.BrowserSettingsStore.HomepageProfile
import ai.sillygirl.browser.BrowserSettingsStore.MismatchKind
import ai.sillygirl.browser.BrowserSettingsStore.SearchEngine
import ai.sillygirl.browser.BrowserSettingsStore.UserAgentProfile
import java.text.NumberFormat

class BrowserSettingsActivity : BaseActivity() {

    private lateinit var settingsStore: BrowserSettingsStore
    private lateinit var historyStore: BrowserHistoryStore

    private lateinit var ivMobileCheck: ImageView
    private lateinit var ivDesktopCheck: ImageView
    private lateinit var ivCustomCheck: ImageView
    private lateinit var editCustomUa: EditText
    private lateinit var tvUaViewportFooter: TextView

    private lateinit var ivSearchBaiduCheck: ImageView
    private lateinit var ivSearchGoogleCheck: ImageView
    private lateinit var ivSearchBingCheck: ImageView

    private lateinit var ivHomeDefaultCheck: ImageView
    private lateinit var ivHomeWenxinCheck: ImageView
    private lateinit var ivHomeCustomCheck: ImageView
    private lateinit var editCustomHomepage: EditText
    private lateinit var tvHomeFooter: TextView

    private lateinit var ivViewportDefaultCheck: ImageView
    private lateinit var ivViewportCustomCheck: ImageView
    private lateinit var layoutCustomViewportEditor: View
    private lateinit var editViewportWidth: EditText
    private lateinit var editViewportHeight: EditText
    private lateinit var layoutMismatchWarning: View
    private lateinit var tvMismatchWarning: TextView
    private lateinit var llViewportPresets: LinearLayout
    private lateinit var tvViewportFooter: TextView

    private lateinit var tvCookieCount: TextView
    private lateinit var rowClearAllCookies: View
    private lateinit var tvClearAllCookies: TextView
    private lateinit var layoutCookieDomainsSection: View
    private lateinit var editCookieFilter: EditText
    private lateinit var llCookieDomains: LinearLayout

    private var showCustomViewportEditor = false
    private var settingsDirty = false

    private data class DomainCookies(val domain: String, val cookieNames: List<String>)
    private val allDomainCookies = mutableListOf<DomainCookies>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser_settings)

        val browser = App.agentService?.getBrowserManager()
        settingsStore = browser?.settingsStore ?: BrowserSettingsStore(this)
        historyStore = browser?.historyStore ?: BrowserHistoryStore(this)

        bindViews()
        setupUserAgentSection()
        setupSearchEngineSection()
        setupHomepageSection()
        setupViewportSection()
        setupCookieSection()
        refreshUi()
        loadDomainCookies()
    }

    private fun bindViews() {
        findViewById<View>(R.id.btn_settings_done).setOnClickListener { finishWithResult() }

        ivMobileCheck = findViewById(R.id.iv_ua_mobile_check)
        ivDesktopCheck = findViewById(R.id.iv_ua_desktop_check)
        ivCustomCheck = findViewById(R.id.iv_ua_custom_check)
        editCustomUa = findViewById(R.id.edit_custom_ua)
        tvUaViewportFooter = findViewById(R.id.tv_ua_viewport_footer)

        ivSearchBaiduCheck = findViewById(R.id.iv_search_baidu_check)
        ivSearchGoogleCheck = findViewById(R.id.iv_search_google_check)
        ivSearchBingCheck = findViewById(R.id.iv_search_bing_check)

        ivHomeDefaultCheck = findViewById(R.id.iv_home_default_check)
        ivHomeWenxinCheck = findViewById(R.id.iv_home_wenxin_check)
        ivHomeCustomCheck = findViewById(R.id.iv_home_custom_check)
        editCustomHomepage = findViewById(R.id.edit_custom_homepage)
        tvHomeFooter = findViewById(R.id.tv_home_footer)

        ivViewportDefaultCheck = findViewById(R.id.iv_viewport_default_check)
        ivViewportCustomCheck = findViewById(R.id.iv_viewport_custom_check)
        layoutCustomViewportEditor = findViewById(R.id.layout_custom_viewport_editor)
        editViewportWidth = findViewById(R.id.edit_viewport_width)
        editViewportHeight = findViewById(R.id.edit_viewport_height)
        layoutMismatchWarning = findViewById(R.id.layout_ua_mismatch_warning)
        tvMismatchWarning = findViewById(R.id.tv_ua_mismatch_warning)
        llViewportPresets = findViewById(R.id.ll_viewport_presets)
        tvViewportFooter = findViewById(R.id.tv_viewport_footer)

        tvCookieCount = findViewById(R.id.tv_cookie_count)
        rowClearAllCookies = findViewById(R.id.row_clear_all_cookies)
        tvClearAllCookies = findViewById(R.id.tv_clear_all_cookies)
        layoutCookieDomainsSection = findViewById(R.id.layout_cookie_domains_section)
        editCookieFilter = findViewById(R.id.edit_cookie_filter)
        llCookieDomains = findViewById(R.id.ll_cookie_domains)
    }

    private fun setupUserAgentSection() {
        findViewById<TextView>(R.id.tv_ua_mobile_preview).text = BrowserSettingsStore.MOBILE_UA
        findViewById<TextView>(R.id.tv_ua_desktop_preview).text = BrowserSettingsStore.DESKTOP_UA
        editCustomUa.setText(settingsStore.customUserAgent)

        findViewById<View>(R.id.row_ua_mobile).setOnClickListener {
            selectUserAgent(UserAgentProfile.MOBILE)
        }
        findViewById<View>(R.id.row_ua_desktop).setOnClickListener {
            selectUserAgent(UserAgentProfile.DESKTOP)
        }
        findViewById<View>(R.id.row_ua_custom).setOnClickListener {
            val custom = editCustomUa.text?.toString()?.trim().orEmpty()
            if (custom.isNotEmpty()) {
                settingsStore.customUserAgent = custom
                selectUserAgent(UserAgentProfile.CUSTOM)
            } else {
                editCustomUa.requestFocus()
            }
        }
        editCustomUa.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                val custom = editCustomUa.text?.toString()?.trim().orEmpty()
                if (custom.isNotEmpty()) {
                    settingsStore.customUserAgent = custom
                    selectUserAgent(UserAgentProfile.CUSTOM)
                }
                true
            } else {
                false
            }
        }
    }

    private fun selectUserAgent(profile: UserAgentProfile) {
        if (settingsStore.userAgentProfile != profile) {
            settingsStore.userAgentProfile = profile
            settingsDirty = true
        }
        refreshUi()
    }

    private fun setupSearchEngineSection() {
        findViewById<View>(R.id.row_search_baidu).setOnClickListener {
            settingsStore.searchEngine = SearchEngine.BAIDU
            refreshUi()
        }
        findViewById<View>(R.id.row_search_google).setOnClickListener {
            settingsStore.searchEngine = SearchEngine.GOOGLE
            refreshUi()
        }
        findViewById<View>(R.id.row_search_bing).setOnClickListener {
            settingsStore.searchEngine = SearchEngine.BING
            refreshUi()
        }
    }

    private fun setupHomepageSection() {
        editCustomHomepage.setText(settingsStore.customHomepage)
        findViewById<View>(R.id.row_home_default).setOnClickListener {
            settingsStore.homepageProfile = HomepageProfile.BAIDU
            refreshUi()
        }
        findViewById<View>(R.id.row_home_wenxin).setOnClickListener {
            settingsStore.homepageProfile = HomepageProfile.WENXIN
            refreshUi()
        }
        findViewById<View>(R.id.row_home_custom).setOnClickListener {
            val url = editCustomHomepage.text?.toString()?.trim().orEmpty()
            if (url.isNotEmpty()) {
                settingsStore.customHomepage = url
                settingsStore.homepageProfile = HomepageProfile.CUSTOM
                editCustomHomepage.setText(settingsStore.customHomepage)
                refreshUi()
            } else {
                editCustomHomepage.requestFocus()
            }
        }
        findViewById<View>(R.id.btn_apply_homepage).setOnClickListener {
            val url = editCustomHomepage.text?.toString()?.trim().orEmpty()
            if (url.isNotEmpty()) {
                settingsStore.customHomepage = url
                settingsStore.homepageProfile = HomepageProfile.CUSTOM
                editCustomHomepage.setText(settingsStore.customHomepage)
            } else {
                settingsStore.customHomepage = ""
                settingsStore.homepageProfile = HomepageProfile.BAIDU
            }
            refreshUi()
        }
        editCustomHomepage.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                val url = editCustomHomepage.text?.toString()?.trim().orEmpty()
                if (url.isNotEmpty()) {
                    settingsStore.customHomepage = url
                    settingsStore.homepageProfile = HomepageProfile.CUSTOM
                    editCustomHomepage.setText(settingsStore.customHomepage)
                }
                refreshUi()
                true
            } else {
                false
            }
        }
    }

    private fun setupViewportSection() {
        showCustomViewportEditor = settingsStore.hasCustomViewport()
        if (settingsStore.customViewportWidth > 0) {
            editViewportWidth.setText(settingsStore.customViewportWidth.toString())
        }
        if (settingsStore.customViewportHeight > 0) {
            editViewportHeight.setText(settingsStore.customViewportHeight.toString())
        }

        findViewById<View>(R.id.row_viewport_default).setOnClickListener {
            settingsStore.setCustomViewport(0, 0)
            editViewportWidth.setText("")
            editViewportHeight.setText("")
            showCustomViewportEditor = false
            settingsDirty = true
            refreshUi()
        }
        findViewById<View>(R.id.row_viewport_custom).setOnClickListener {
            showCustomViewportEditor = true
            commitCustomViewport()
            refreshUi()
        }
        findViewById<View>(R.id.btn_apply_viewport).setOnClickListener {
            commitCustomViewport()
            refreshUi()
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateMismatchWarning()
        }
        editViewportWidth.addTextChangedListener(watcher)
        editViewportHeight.addTextChangedListener(watcher)

        buildPresetChips()
    }

    private fun buildPresetChips() {
        llViewportPresets.removeAllViews()
        val dp = resources.displayMetrics.density
        val activeW = settingsStore.customViewportWidth
        val activeH = settingsStore.customViewportHeight

        for (preset in BrowserSettingsStore.VIEWPORT_PRESETS) {
            val selected = activeW == preset.width && activeH == preset.height
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                setBackgroundResource(
                    if (selected) R.drawable.bg_browser_tab_selected
                    else R.drawable.bg_browser_tab_normal
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (8 * dp).toInt()
                }
                setOnClickListener {
                    editViewportWidth.setText(preset.width.toString())
                    editViewportHeight.setText(preset.height.toString())
                    settingsStore.setCustomViewport(preset.width, preset.height)
                    settingsDirty = true
                    refreshUi()
                }
            }
            val titleTv = TextView(this).apply {
                text = preset.label
                textSize = 12f
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (selected) R.color.settings_accent else R.color.settings_title
                    )
                )
            }
            val sizeTv = TextView(this).apply {
                text = "${preset.width}×${preset.height}"
                textSize = 10f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(ContextCompat.getColor(context, R.color.settings_summary))
            }
            chip.addView(titleTv)
            chip.addView(sizeTv)
            llViewportPresets.addView(chip)
        }
    }

    private fun commitCustomViewport() {
        val w = editViewportWidth.text?.toString()?.trim()?.toIntOrNull() ?: 0
        val h = editViewportHeight.text?.toString()?.trim()?.toIntOrNull() ?: 0
        if (w > 0 && h > 0) {
            settingsStore.setCustomViewport(w, h)
            settingsDirty = true
        }
    }

    private fun refreshUi() {
        val profile = settingsStore.userAgentProfile
        ivMobileCheck.visibility = if (profile == UserAgentProfile.MOBILE) View.VISIBLE else View.INVISIBLE
        ivDesktopCheck.visibility = if (profile == UserAgentProfile.DESKTOP) View.VISIBLE else View.INVISIBLE
        ivCustomCheck.visibility = if (profile == UserAgentProfile.CUSTOM) View.VISIBLE else View.INVISIBLE

        val engine = settingsStore.searchEngine
        ivSearchBaiduCheck.visibility = if (engine == SearchEngine.BAIDU) View.VISIBLE else View.INVISIBLE
        ivSearchGoogleCheck.visibility = if (engine == SearchEngine.GOOGLE) View.VISIBLE else View.INVISIBLE
        ivSearchBingCheck.visibility = if (engine == SearchEngine.BING) View.VISIBLE else View.INVISIBLE

        val homeProfile = settingsStore.homepageProfile
        ivHomeDefaultCheck.visibility = if (homeProfile == HomepageProfile.BAIDU) View.VISIBLE else View.INVISIBLE
        ivHomeWenxinCheck.visibility = if (homeProfile == HomepageProfile.WENXIN) View.VISIBLE else View.INVISIBLE
        ivHomeCustomCheck.visibility = if (homeProfile == HomepageProfile.CUSTOM) View.VISIBLE else View.INVISIBLE
        tvHomeFooter.text = getString(R.string.browser_settings_home_footer, settingsStore.homeUrl())

        val uaVp = when (profile) {
            UserAgentProfile.DESKTOP -> formatSize(
                BrowserSettingsStore.DEFAULT_DESKTOP_WIDTH,
                BrowserSettingsStore.DEFAULT_DESKTOP_HEIGHT
            )
            UserAgentProfile.MOBILE, UserAgentProfile.CUSTOM ->
                getString(R.string.browser_settings_viewport_default_label)
        }
        tvUaViewportFooter.text = getString(R.string.browser_settings_viewport_footer, uaVp)

        val customActive = settingsStore.hasCustomViewport()
        ivViewportDefaultCheck.visibility = if (!customActive) View.VISIBLE else View.INVISIBLE
        ivViewportCustomCheck.visibility = if (customActive) View.VISIBLE else View.INVISIBLE
        layoutCustomViewportEditor.visibility = if (showCustomViewportEditor) View.VISIBLE else View.GONE

        val resolved = settingsStore.resolvedViewportSize(profile)
        val resolvedText = if (resolved != null) {
            formatSize(resolved.width, resolved.height)
        } else {
            getString(R.string.browser_settings_viewport_default_label)
        }
        tvViewportFooter.text = if (customActive) {
            getString(R.string.browser_settings_viewport_using_custom, resolvedText)
        } else {
            getString(R.string.browser_settings_viewport_using_default, resolvedText)
        }

        buildPresetChips()
        updateMismatchWarning()
    }

    private fun updateMismatchWarning() {
        val stagedW = editViewportWidth.text?.toString()?.trim()?.toIntOrNull()
        val width = if (stagedW != null && stagedW > 0) stagedW else settingsStore.customViewportWidth
        val mismatch = BrowserSettingsStore.isUaViewportMismatch(width, settingsStore.userAgentProfile)
        when (mismatch) {
            MismatchKind.WIDE_VIEWPORT_WITH_MOBILE_UA -> {
                tvMismatchWarning.setText(R.string.browser_settings_ua_mismatch_wide)
                layoutMismatchWarning.visibility = View.VISIBLE
            }
            MismatchKind.NARROW_VIEWPORT_WITH_DESKTOP_UA -> {
                tvMismatchWarning.setText(R.string.browser_settings_ua_mismatch_narrow)
                layoutMismatchWarning.visibility = View.VISIBLE
            }
            null -> layoutMismatchWarning.visibility = View.GONE
        }
    }

    private fun setupCookieSection() {
        rowClearAllCookies.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.browser_settings_cookies_confirm_title)
                .setMessage(R.string.browser_settings_cookies_confirm_msg)
                .setPositiveButton(R.string.browser_settings_cookies_clear_all) { _, _ ->
                    clearAllCookies()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        editCookieFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = renderDomainCookies()
        })
    }

    private fun loadDomainCookies() {
        val cm = CookieManager.getInstance()
        val domains = linkedSetOf<String>()
        domains.addAll(historyStore.knownDomains())
        App.agentService?.getBrowserManager()?.let { manager ->
            // Include any currently open tab URLs via history or known hosts
        }
        allDomainCookies.clear()
        for (domain in domains.sorted()) {
            val raw = cm.getCookie("https://$domain").orEmpty()
            if (raw.isBlank()) continue
            val names = raw.split(';')
                .mapNotNull { part -> part.trim().substringBefore('=').trim().takeIf { it.isNotEmpty() } }
                .distinct()
            if (names.isNotEmpty()) {
                allDomainCookies.add(DomainCookies(domain, names))
            }
        }
        renderDomainCookies()
    }

    private fun renderDomainCookies() {
        val total = allDomainCookies.sumOf { it.cookieNames.size }
        tvCookieCount.text = total.toString()
        val hasCookies = CookieManager.getInstance().hasCookies() || total > 0
        rowClearAllCookies.isEnabled = hasCookies
        tvClearAllCookies.alpha = if (hasCookies) 1f else 0.4f

        val query = editCookieFilter.text?.toString()?.trim().orEmpty()
        val filtered = if (query.isEmpty()) {
            allDomainCookies
        } else {
            allDomainCookies.filter { it.domain.contains(query, ignoreCase = true) }
        }

        layoutCookieDomainsSection.visibility =
            if (allDomainCookies.isEmpty()) View.GONE else View.VISIBLE

        llCookieDomains.removeAllViews()
        val dp = resources.displayMetrics.density
        filtered.forEachIndexed { index, item ->
            if (index > 0) {
                val divider = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1
                    ).apply { marginStart = (14 * dp).toInt() }
                    setBackgroundColor(ContextCompat.getColor(context, R.color.settings_divider))
                }
                llCookieDomains.addView(divider)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val domainTv = TextView(this).apply {
                text = item.domain
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.settings_title))
            }
            val countTv = TextView(this).apply {
                text = getString(R.string.browser_settings_cookies_domain_count, item.cookieNames.size)
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.settings_summary))
            }
            textCol.addView(domainTv)
            textCol.addView(countTv)

            val deleteBtn = ImageButton(this).apply {
                setImageResource(R.drawable.ic_storage_delete)
                setColorFilter(ContextCompat.getColor(context, R.color.color_danger))
                background = ContextCompat.getDrawable(
                    context,
                    android.R.drawable.list_selector_background
                )
                setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
                setOnClickListener { clearCookiesForDomain(item) }
            }

            row.addView(textCol)
            row.addView(deleteBtn)
            llCookieDomains.addView(row)
        }
    }

    private fun clearCookiesForDomain(item: DomainCookies) {
        val cm = CookieManager.getInstance()
        val urls = listOf("https://${item.domain}", "http://${item.domain}")
        for (url in urls) {
            for (name in item.cookieNames) {
                cm.setCookie(url, "$name=; Max-Age=0; path=/")
            }
        }
        cm.flush()
        allDomainCookies.removeAll { it.domain == item.domain }
        renderDomainCookies()
    }

    private fun clearAllCookies() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies {
            cm.flush()
            runOnUiThread {
                WebStorage.getInstance().deleteAllData()
                allDomainCookies.clear()
                renderDomainCookies()
                Toast.makeText(this, R.string.browser_settings_cookies_cleared, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun formatSize(w: Int, h: Int): String {
        val fmt = NumberFormat.getIntegerInstance()
        return "${fmt.format(w)}×${fmt.format(h)}"
    }

    private fun finishWithResult() {
        val custom = editCustomUa.text?.toString()?.trim().orEmpty()
        if (settingsStore.userAgentProfile == UserAgentProfile.CUSTOM &&
            custom.isNotEmpty() &&
            custom != settingsStore.customUserAgent
        ) {
            settingsStore.customUserAgent = custom
            settingsDirty = true
        }
        if (settingsDirty) {
            App.agentService?.getBrowserManager()?.applySettingsToAllTabs()
            setResult(RESULT_OK)
        }
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finishWithResult()
    }
}
