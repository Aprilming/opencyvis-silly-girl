package ai.sillygirl.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import ai.sillygirl.BaseActivity
import androidx.core.content.ContextCompat
import ai.sillygirl.App
import ai.sillygirl.R
import ai.sillygirl.browser.BrowserSettingsStore.UserAgentProfile
import ai.sillygirl.browser.WebViewBrowser
import ai.sillygirl.browser.WebViewBrowser.TabInfo
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Visible host for the shared multi-tab [WebViewBrowser] driven by `browser_use`
 * and direct user interaction.
 */
class BrowserActivity : BaseActivity() {

    private var manager: WebViewBrowser? = null
    private var ownedByActivity = false

    private lateinit var topBar: View
    private lateinit var tabBarScroll: View
    private lateinit var addressBar: View
    private lateinit var dividerTop: View
    private lateinit var dividerBottom: View
    private lateinit var bottomToolbar: View

    private lateinit var ivUaIcon: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var llTabStrip: LinearLayout
    private lateinit var btnNewTab: ImageButton
    private lateinit var tvTabCount: TextView

    private lateinit var urlInput: EditText
    private lateinit var btnUrlClear: ImageButton
    private lateinit var btnBookmarkToggle: ImageButton
    private lateinit var btnReloadStop: ImageButton
    private lateinit var progressBar: ProgressBar

    private lateinit var container: FrameLayout
    private lateinit var layoutError: View
    private lateinit var tvErrorDetail: TextView
    private lateinit var btnExitFullscreen: ImageButton

    private lateinit var btnNavBack: ImageButton
    private lateinit var btnNavForward: ImageButton
    private lateinit var btnNavShare: ImageButton
    private lateinit var tvNavTabCount: TextView

    private var isFullscreen = false
    private var latestTabs: List<TabInfo> = emptyList()
    private var latestActiveTabId: Int = -1

    private val historyLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val url = result.data?.getStringExtra(BrowserHistoryActivity.EXTRA_URL)
            if (!url.isNullOrBlank()) {
                manager?.loadUserUrl(url)
            }
        }
    }

    private val bookmarksLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val url = result.data?.getStringExtra(BrowserBookmarksActivity.EXTRA_URL)
            if (!url.isNullOrBlank()) {
                manager?.loadUserUrl(url)
            }
        }
    }

    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && ownedByActivity) {
            manager?.applySettingsToAllTabs()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser)

        bindViews()
        setupListeners()

        val serviceManager = App.agentService?.getBrowserManager()
        manager = serviceManager ?: WebViewBrowser(this).also { ownedByActivity = true }

        manager?.setOnUrlChangedListener { url ->
            if (!urlInput.hasFocus()) {
                urlInput.setText(url)
                urlInput.setSelection(urlInput.text?.length ?: 0)
            }
        }
        manager?.setUiListener { tabs, activeId ->
            latestTabs = tabs
            latestActiveTabId = activeId
            renderState(tabs, activeId)
        }
        manager?.attachTo(container)
    }

    private fun bindViews() {
        topBar = findViewById(R.id.ll_top_bar)
        tabBarScroll = findViewById(R.id.hsv_tab_bar)
        addressBar = findViewById(R.id.ll_address_bar)
        dividerTop = findViewById(R.id.divider_top)
        dividerBottom = findViewById(R.id.divider_bottom)
        bottomToolbar = findViewById(R.id.ll_bottom_toolbar)

        ivUaIcon = findViewById(R.id.iv_browser_ua_icon)
        tvTitle = findViewById(R.id.tv_browser_title)
        llTabStrip = findViewById(R.id.ll_tab_strip)
        btnNewTab = findViewById(R.id.btn_new_tab)
        tvTabCount = findViewById(R.id.tv_tab_count)

        urlInput = findViewById(R.id.edit_browser_url)
        btnUrlClear = findViewById(R.id.btn_url_clear)
        btnBookmarkToggle = findViewById(R.id.btn_bookmark_toggle)
        btnReloadStop = findViewById(R.id.btn_browser_reload)
        progressBar = findViewById(R.id.progress_browser)

        container = findViewById(R.id.browser_container)
        layoutError = findViewById(R.id.layout_browser_error)
        tvErrorDetail = findViewById(R.id.tv_browser_error_detail)
        btnExitFullscreen = findViewById(R.id.btn_exit_fullscreen)

        btnNavBack = findViewById(R.id.btn_nav_back)
        btnNavForward = findViewById(R.id.btn_nav_forward)
        btnNavShare = findViewById(R.id.btn_nav_share)
        tvNavTabCount = findViewById(R.id.tv_nav_tab_count)
    }

    private fun setupListeners() {
        findViewById<View>(R.id.btn_browser_done).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_browser_history).setOnClickListener {
            historyLauncher.launch(Intent(this, BrowserHistoryActivity::class.java))
        }
        findViewById<View>(R.id.btn_browser_bookmarks).setOnClickListener {
            bookmarksLauncher.launch(Intent(this, BrowserBookmarksActivity::class.java))
        }
        findViewById<View>(R.id.btn_browser_downloads).setOnClickListener {
            startActivity(Intent(this, BrowserDownloadsActivity::class.java))
        }
        findViewById<View>(R.id.btn_browser_settings).setOnClickListener {
            settingsLauncher.launch(Intent(this, BrowserSettingsActivity::class.java))
        }
        btnBookmarkToggle.setOnClickListener { toggleBookmark() }

        btnNewTab.setOnClickListener { manager?.newTab(select = true) }

        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                submitUrl()
                true
            } else {
                false
            }
        }
        urlInput.setOnFocusChangeListener { _, hasFocus ->
            updateClearButtonVisibility(hasFocus)
        }
        urlInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateClearButtonVisibility(urlInput.hasFocus())
        })
        btnUrlClear.setOnClickListener {
            urlInput.setText("")
            urlInput.requestFocus()
        }

        btnReloadStop.setOnClickListener {
            val active = latestTabs.firstOrNull { it.id == latestActiveTabId }
            if (active?.isLoading == true) {
                manager?.userStopLoading()
            } else {
                manager?.userReload()
            }
        }

        findViewById<View>(R.id.btn_browser_retry).setOnClickListener {
            manager?.userReload()
        }

        btnNavBack.setOnClickListener { manager?.userGoBack() }
        btnNavForward.setOnClickListener { manager?.userGoForward() }
        btnNavShare.setOnClickListener { shareCurrentUrl() }
        findViewById<View>(R.id.btn_nav_tabs).setOnClickListener { showTabSwitcherSheet() }
        findViewById<View>(R.id.btn_nav_home).setOnClickListener {
            val homeUrl = manager?.settingsStore?.homeUrl() ?: "https://wenxin.baidu.com/"
            manager?.loadUserUrl(homeUrl)
        }
        btnExitFullscreen.setOnClickListener { setFullscreen(false) }
    }

    private fun updateClearButtonVisibility(hasFocus: Boolean) {
        btnUrlClear.visibility =
            if (hasFocus && !urlInput.text.isNullOrEmpty()) View.VISIBLE else View.GONE
    }

    private fun submitUrl() {
        val input = urlInput.text?.toString()?.trim().orEmpty()
        if (input.isEmpty()) return
        manager?.loadUserUrl(input)
        urlInput.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(urlInput.windowToken, 0)
    }

    private fun renderState(tabs: List<TabInfo>, activeId: Int) {
        val active = tabs.firstOrNull { it.id == activeId } ?: tabs.firstOrNull()

        // Title & UA icon
        val title = active?.title?.takeIf { it.isNotBlank() }
        tvTitle.text = title ?: getString(R.string.browser_title)
        ivUaIcon.setImageResource(
            when (active?.userAgentProfile) {
                UserAgentProfile.DESKTOP -> R.drawable.ic_desktop
                UserAgentProfile.CUSTOM -> R.drawable.ic_edit
                else -> R.drawable.ic_smartphone
            }
        )

        // Address bar
        if (!urlInput.hasFocus()) {
            val targetUrl = active?.url.orEmpty()
            if (urlInput.text?.toString() != targetUrl) {
                urlInput.setText(targetUrl)
                urlInput.setSelection(targetUrl.length)
            }
        }

        // Loading progress & reload/stop icon
        val loading = active?.isLoading == true
        if (loading) {
            progressBar.visibility = View.VISIBLE
            progressBar.progress = (active?.progress ?: 0).coerceIn(5, 100)
            btnReloadStop.setImageResource(R.drawable.ic_close)
            btnReloadStop.contentDescription = getString(R.string.browser_cd_stop)
        } else {
            progressBar.visibility = View.GONE
            btnReloadStop.setImageResource(R.drawable.ic_refresh)
            btnReloadStop.contentDescription = getString(R.string.browser_cd_reload)
        }

        // Error overlay
        val error = active?.error
        if (!error.isNullOrBlank()) {
            tvErrorDetail.text = error
            layoutError.visibility = View.VISIBLE
        } else {
            layoutError.visibility = View.GONE
        }

        // Bottom toolbar buttons
        val canBack = active?.canGoBack == true
        val canForward = active?.canGoForward == true
        val hasUrl = !active?.url.isNullOrBlank() && active?.url != "about:blank"

        btnNavBack.isEnabled = canBack
        btnNavBack.alpha = if (canBack) 1f else 0.35f
        btnNavForward.isEnabled = canForward
        btnNavForward.alpha = if (canForward) 1f else 0.35f
        btnNavShare.isEnabled = hasUrl
        btnNavShare.alpha = if (hasUrl) 1f else 0.35f

        val bookmarked = hasUrl && manager?.bookmarkStore?.isBookmarked(active?.url) == true
        btnBookmarkToggle.isEnabled = hasUrl
        btnBookmarkToggle.alpha = if (hasUrl) 1f else 0.35f
        btnBookmarkToggle.setImageResource(
            if (bookmarked) R.drawable.ic_star else R.drawable.ic_star_outline
        )
        btnBookmarkToggle.setColorFilter(
            ContextCompat.getColor(
                this,
                if (bookmarked) R.color.settings_accent else R.color.on_surface_muted
            )
        )

        tvNavTabCount.text = tabs.size.coerceAtLeast(1).toString()
        tvTabCount.text = "${tabs.size}/${WebViewBrowser.MAX_TABS}"
        btnNewTab.isEnabled = tabs.size < WebViewBrowser.MAX_TABS
        btnNewTab.alpha = if (btnNewTab.isEnabled) 1f else 0.4f

        renderTabStrip(tabs, activeId)
    }

    private fun renderTabStrip(tabs: List<TabInfo>, activeId: Int) {
        llTabStrip.removeAllViews()
        val dp = resources.displayMetrics.density

        tabs.forEachIndexed { index, tab ->
            val isSelected = tab.id == activeId
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((10 * dp).toInt(), (5 * dp).toInt(), (6 * dp).toInt(), (5 * dp).toInt())
                setBackgroundResource(
                    if (isSelected) R.drawable.bg_browser_tab_selected
                    else R.drawable.bg_browser_tab_normal
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (28 * dp).toInt()
                ).apply {
                    marginEnd = (6 * dp).toInt()
                }
                setOnClickListener { manager?.selectTab(tab.id) }
            }

            val globe = ImageView(this).apply {
                setImageResource(R.drawable.ic_globe)
                setColorFilter(
                    ContextCompat.getColor(
                        context,
                        if (isSelected) R.color.settings_accent else R.color.on_surface_muted
                    )
                )
                layoutParams = LinearLayout.LayoutParams((14 * dp).toInt(), (14 * dp).toInt()).apply {
                    marginEnd = (5 * dp).toInt()
                }
            }

            val label = TextView(this).apply {
                text = tabDisplayName(tab, index + 1)
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = (120 * dp).toInt()
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (isSelected) R.color.settings_accent else R.color.on_surface
                    )
                )
                if (isSelected) setTypeface(null, android.graphics.Typeface.BOLD)
            }

            val closeBtn = ImageButton(this).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(ContextCompat.getColor(context, R.color.on_surface_muted))
                background = ContextCompat.getDrawable(
                    context,
                    android.R.drawable.list_selector_background
                )
                contentDescription = getString(R.string.browser_cd_close_tab)
                setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply {
                    marginStart = (4 * dp).toInt()
                }
                setOnClickListener { manager?.closeTab(tab.id) }
            }

            chip.addView(globe)
            chip.addView(label)
            chip.addView(closeBtn)
            llTabStrip.addView(chip)
        }
    }

    private fun tabDisplayName(tab: TabInfo, position: Int): String {
        if (tab.title.isNotBlank()) return tab.title
        if (tab.url.isNotBlank() && tab.url != "about:blank") return tab.url
        return getString(R.string.browser_tab_default, position)
    }

    private fun toggleBookmark() {
        val browser = manager ?: return
        val active = latestTabs.firstOrNull { it.id == latestActiveTabId } ?: return
        val url = active.url.takeIf { it.isNotBlank() && it != "about:blank" } ?: return
        if (browser.bookmarkStore.isBookmarked(url)) {
            browser.bookmarkStore.removeByUrl(url)
            Toast.makeText(this, R.string.browser_bookmark_removed_toast, Toast.LENGTH_SHORT).show()
        } else {
            browser.bookmarkStore.add(url, active.title)
            Toast.makeText(this, R.string.browser_bookmarked_toast, Toast.LENGTH_SHORT).show()
        }
        renderState(latestTabs, latestActiveTabId)
    }

    private fun shareCurrentUrl() {
        val url = latestTabs.firstOrNull { it.id == latestActiveTabId }?.url
            ?.takeIf { it.isNotBlank() && it != "about:blank" } ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        startActivity(Intent.createChooser(shareIntent, getString(R.string.browser_cd_share)))
    }

    private fun showTabSwitcherSheet() {
        val dialog = BottomSheetDialog(this)
        val dp = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.surface))
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt())
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (12 * dp).toInt())
        }
        val titleTv = TextView(this).apply {
            text = getString(R.string.browser_tabs_title, latestTabs.size, WebViewBrowser.MAX_TABS)
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.on_surface))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val newTabBtn = TextView(this).apply {
            text = getString(R.string.browser_new_tab)
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.settings_accent))
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            isEnabled = latestTabs.size < WebViewBrowser.MAX_TABS
            alpha = if (isEnabled) 1f else 0.4f
            setOnClickListener {
                manager?.newTab(select = true)
                dialog.dismiss()
            }
        }
        header.addView(titleTv)
        header.addView(newTabBtn)
        root.addView(header)

        latestTabs.forEachIndexed { index, tab ->
            val isSelected = tab.id == latestActiveTabId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
                setBackgroundResource(
                    if (isSelected) R.drawable.bg_browser_tab_selected
                    else R.drawable.bg_browser_tab_normal
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * dp).toInt()
                }
                setOnClickListener {
                    manager?.selectTab(tab.id)
                    dialog.dismiss()
                }
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val rowTitle = TextView(this).apply {
                text = tabDisplayName(tab, index + 1)
                textSize = 14f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(ContextCompat.getColor(context, R.color.on_surface))
                if (isSelected) setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val rowUrl = TextView(this).apply {
                text = tab.url.ifBlank { "about:blank" }
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(ContextCompat.getColor(context, R.color.on_surface_muted))
            }
            textCol.addView(rowTitle)
            textCol.addView(rowUrl)

            val closeBtn = ImageButton(this).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(ContextCompat.getColor(context, R.color.on_surface_muted))
                background = ContextCompat.getDrawable(
                    context,
                    android.R.drawable.list_selector_background
                )
                setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
                setOnClickListener {
                    manager?.closeTab(tab.id)
                    dialog.dismiss()
                }
            }

            row.addView(textCol)
            row.addView(closeBtn)
            root.addView(row)
        }

        dialog.setContentView(root)
        dialog.show()
    }

    private fun setFullscreen(fullscreen: Boolean) {
        isFullscreen = fullscreen
        val chromeVisibility = if (fullscreen) View.GONE else View.VISIBLE
        topBar.visibility = chromeVisibility
        tabBarScroll.visibility = chromeVisibility
        addressBar.visibility = chromeVisibility
        dividerTop.visibility = chromeVisibility
        dividerBottom.visibility = chromeVisibility
        bottomToolbar.visibility = chromeVisibility
        btnExitFullscreen.visibility = if (fullscreen) View.VISIBLE else View.GONE
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isFullscreen) {
            setFullscreen(false)
            return
        }
        val active = latestTabs.firstOrNull { it.id == latestActiveTabId }
        if (active?.canGoBack == true) {
            manager?.userGoBack()
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        val browser = manager
        browser?.setOnUrlChangedListener(null)
        browser?.setUiListener(null)
        if (browser != null) {
            browser.detachFrom(container)
            if (ownedByActivity) {
                browser.destroy()
            }
        }
        manager = null
        super.onDestroy()
    }
}
