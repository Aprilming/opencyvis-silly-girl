package ai.sillygirl.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import ai.sillygirl.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * App-owned multi-tab WebView browser that powers both `browser_use` and the
 * visible [ai.sillygirl.ui.BrowserActivity].
 *
 * Each conversation gets its own isolated [BrowserSession] (independent tab
 * pool and navigation state) so starting a new conversation enters a clean
 * browser environment.
 */
class WebViewBrowser(private val context: Context) {

    data class TabInfo(
        val id: Int,
        val url: String,
        val title: String,
        val isLoading: Boolean,
        val progress: Int,
        val canGoBack: Boolean,
        val canGoForward: Boolean,
        val error: String?,
        val userAgentProfile: BrowserSettingsStore.UserAgentProfile
    )

    fun interface UiListener {
        fun onStateChanged(tabs: List<TabInfo>, activeTabId: Int)
    }

    private class TabState(
        val id: Int,
        var webView: WebView,
        var userAgentProfile: BrowserSettingsStore.UserAgentProfile,
        var appliedUserAgent: String,
        var currentUrl: String = "",
        var currentTitle: String = "",
        var isLoading: Boolean = false,
        var progress: Int = 0,
        var lastNavigationError: String? = null,
        var lastImageWidth: Int = 0,
        var lastImageHeight: Int = 0
    ) {
        fun toInfo(): TabInfo = TabInfo(
            id = id,
            url = currentUrl,
            title = currentTitle,
            isLoading = isLoading,
            progress = progress,
            canGoBack = webView.canGoBack(),
            canGoForward = webView.canGoForward(),
            error = lastNavigationError,
            userAgentProfile = userAgentProfile
        )
    }

    private class BrowserSession {
        val tabs = mutableListOf<TabState>()
        var nextTabId = 1
        var activeTabId: Int = -1
    }

    companion object {
        private const val TAG = "WebViewBrowser"
        const val MAX_TABS = 10
        private const val DRAFT_PREFIX = "draft_"
        private const val NAVIGATION_TIMEOUT_MS = 30_000L
        private const val JS_TIMEOUT_MS = 15_000L
        private const val SETTLE_MS = 450L
        private const val ACTION_SETTLE_MS = 350L
        private const val HISTORY_SETTLE_MAX_MS = 7_000L
        private const val MAX_TEXT_CHARS = 14_000
        private const val MAX_JS_RESULT_CHARS = 10_000
        private const val JPEG_QUALITY = 72
        private const val MAX_IMAGE_DIMENSION = 1600
        private const val MAX_FULL_PAGE_HEIGHT_PX = 16_384
        private const val MAX_HEADLESS_DIM_PX = 4096

        fun conversationKey(conversationId: Long): String = "conv_$conversationId"
    }

    val settingsStore = BrowserSettingsStore(context)
    val historyStore = BrowserHistoryStore(context)
    val bookmarkStore = BrowserBookmarkStore(context)
    val downloadStore = BrowserDownloadStore(context)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val actionMutex = Mutex()

    private val sessions = linkedMapOf<String, BrowserSession>()
    private var activeSessionKey: String = newDraftKey()
    @Volatile private var closed = false
    private var pendingNavigation: CompletableDeferred<Boolean>? = null
    private var attachedContainer: ViewGroup? = null
    @Volatile private var uiListener: UiListener? = null
    @Volatile private var urlListener: ((String) -> Unit)? = null

    private fun newDraftKey(): String = DRAFT_PREFIX + UUID.randomUUID().toString()

    private val currentSession: BrowserSession
        get() = sessions.getOrPut(activeSessionKey) { BrowserSession() }

    private val tabs: MutableList<TabState>
        get() = currentSession.tabs

    private var activeTabId: Int
        get() = currentSession.activeTabId
        set(value) {
            currentSession.activeTabId = value
        }

    private val density: Float
        get() = context.resources.displayMetrics.density
    private val screenWidthPx: Int
        get() = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
    private val screenHeightPx: Int
        get() = context.resources.displayMetrics.heightPixels.coerceAtLeast(1)

    private val activeTab: TabState?
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()

    private val webView: WebView?
        get() = activeTab?.webView

    private val currentUrl: String
        get() = activeTab?.currentUrl.orEmpty()

    private val currentTitle: String
        get() = activeTab?.currentTitle.orEmpty()

    private val isLoading: Boolean
        get() = activeTab?.isLoading == true

    // ── Conversation session isolation ──────────────────────────────────

    /**
     * Switch to a fresh browser environment for a new conversation.
     * Any previous unpersisted draft session is destroyed.
     */
    fun resetForNewConversation() {
        mainHandler.post {
            if (closed) return@post
            val oldKey = activeSessionKey
            if (oldKey.startsWith(DRAFT_PREFIX)) {
                sessions.remove(oldKey)?.let { destroySessionOnMain(it) }
            } else {
                detachSessionViewsOnMain(sessions[oldKey])
            }
            activeSessionKey = newDraftKey()
            ensureActiveTabOnMain()
            mountActiveTabIfAttached()
            notifyUrlChanged(activeTab?.currentUrl)
            notifyUiState()
        }
    }

    /**
     * Bind the current draft session to a newly created [conversationId],
     * or switch to the session already associated with [conversationId].
     */
    fun bindDraftSession(conversationId: Long) {
        val targetKey = conversationKey(conversationId)
        mainHandler.post {
            if (closed || activeSessionKey == targetKey) return@post
            val oldKey = activeSessionKey
            if (oldKey.startsWith(DRAFT_PREFIX) && !sessions.containsKey(targetKey)) {
                val draft = sessions.remove(oldKey)
                if (draft != null) {
                    sessions[targetKey] = draft
                }
                activeSessionKey = targetKey
            } else {
                switchSessionOnMain(targetKey)
            }
        }
    }

    /**
     * Switch the active browser environment to [conversationId].
     */
    fun switchSession(conversationId: Long) {
        val targetKey = conversationKey(conversationId)
        mainHandler.post {
            if (closed || activeSessionKey == targetKey) return@post
            switchSessionOnMain(targetKey)
        }
    }

    private fun switchSessionOnMain(targetKey: String) {
        val oldKey = activeSessionKey
        if (oldKey.startsWith(DRAFT_PREFIX)) {
            sessions.remove(oldKey)?.let { destroySessionOnMain(it) }
        } else {
            detachSessionViewsOnMain(sessions[oldKey])
        }
        activeSessionKey = targetKey
        ensureActiveTabOnMain()
        mountActiveTabIfAttached()
        notifyUrlChanged(activeTab?.currentUrl)
        notifyUiState()
    }

    private fun detachSessionViewsOnMain(session: BrowserSession?) {
        val container = attachedContainer ?: return
        session ?: return
        for (tab in session.tabs) {
            if (tab.webView.parent === container) {
                container.removeView(tab.webView)
            }
            applyHeadlessLayout(tab)
        }
    }

    private fun destroySessionOnMain(session: BrowserSession) {
        val container = attachedContainer
        for (tab in session.tabs) {
            if (container != null && tab.webView.parent === container) {
                container.removeView(tab.webView)
            }
            destroyWebView(tab.webView)
        }
        session.tabs.clear()
    }

    /**
     * Single entry point used by the agent loop. Serialized because the model
     * runs one step at a time and concurrent JS on one WebView is unsafe.
     */
    suspend fun execute(input: BrowserActionInput): BrowserResult = actionMutex.withLock {
        if (closed) {
            return@withLock BrowserResult.error("Browser session is closed")
        }
        try {
            ensureWebView()
            val result = when (input.action) {
                BrowserAction.NAVIGATE -> navigate(input)
                BrowserAction.SCREENSHOT -> screenshot(input.fullPage)
                BrowserAction.CLICK -> click(input)
                BrowserAction.TYPE -> type(input)
                BrowserAction.PRESS_ENTER -> pressEnter()
                BrowserAction.GET_TEXT -> getText(input)
                BrowserAction.GET_READABLE -> getReadable()
                BrowserAction.SCROLL -> scroll(input)
                BrowserAction.GET_PAGE_INFO -> getPageInfo()
                BrowserAction.EXECUTE_JS -> executeJs(input)
                BrowserAction.FIND_ELEMENTS -> findElements(input)
                BrowserAction.HOVER -> hover(input)
                BrowserAction.WAIT_FOR_DOM_STABLE -> waitForDomStable(input)
                BrowserAction.GO_BACK -> history(BrowserAction.GO_BACK)
                BrowserAction.GO_FORWARD -> history(BrowserAction.GO_FORWARD)
                BrowserAction.RELOAD -> reload()
                BrowserAction.SET_USER_AGENT -> setUserAgent(input)
                BrowserAction.SET_VIEWPORT -> setViewport(input)
                BrowserAction.SET_SEARCH_ENGINE -> setSearchEngine(input)
                BrowserAction.SET_HOMEPAGE -> setHomepage(input)
                BrowserAction.GO_HOME -> goHome()
                BrowserAction.NEW_TAB -> aiNewTab(input)
                BrowserAction.CLOSE_TAB -> aiCloseTab(input)
                BrowserAction.LIST_TABS -> aiListTabs()
                BrowserAction.SELECT_TAB -> aiSelectTab(input)
                BrowserAction.ADD_BOOKMARK -> aiAddBookmark(input)
                BrowserAction.REMOVE_BOOKMARK -> aiRemoveBookmark(input)
                BrowserAction.LIST_BOOKMARKS -> aiListBookmarks()
                BrowserAction.GET_HISTORY -> aiGetHistory()
                BrowserAction.CLEAR_HISTORY -> aiClearHistory()
                BrowserAction.DOWNLOAD_FILE -> aiDownloadFile(input)
                BrowserAction.LIST_DOWNLOADS -> aiListDownloads()
            }
            runCatching { attachSnapshot(result) }.getOrElse {
                Log.w(TAG, "Snapshot after ${input.action.value} failed: ${it.message}")
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Browser action ${input.action.value} failed", e)
            BrowserResult.error(e.message ?: "Browser action failed")
        }
    }

    fun destroy() {
        closed = true
        mainHandler.post {
            pendingNavigation?.complete(false)
            pendingNavigation = null
            attachedContainer = null
            val allSessions = sessions.values.toList()
            sessions.clear()
            for (session in allSessions) {
                destroySessionOnMain(session)
            }
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    // ── Multi-tab & UI lifecycle ────────────────────────────────────────

    fun setUiListener(listener: UiListener?) {
        uiListener = listener
        if (listener != null) {
            mainHandler.post {
                if (!closed) {
                    ensureActiveTabOnMain()
                    notifyUiState()
                }
            }
        }
    }

    fun setOnUrlChangedListener(listener: ((String) -> Unit)?) {
        urlListener = listener
    }

    fun newTab(select: Boolean = true) {
        mainHandler.post {
            if (closed || tabs.size >= MAX_TABS) return@post
            val tab = createTabOnMain()
            if (select) {
                activeTabId = tab.id
                mountActiveTabIfAttached()
            }
            notifyUiState()
        }
    }

    fun selectTab(tabId: Int) {
        mainHandler.post {
            if (closed || activeTabId == tabId) return@post
            if (tabs.none { it.id == tabId }) return@post
            activeTabId = tabId
            mountActiveTabIfAttached()
            notifyUrlChanged(activeTab?.currentUrl)
            notifyUiState()
        }
    }

    fun closeTab(tabId: Int) {
        mainHandler.post {
            if (closed) return@post
            closeTabOnMain(tabId)
        }
    }

    private fun closeTabOnMain(tabId: Int): Boolean {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return false
        val removed = tabs.removeAt(index)
        (removed.webView.parent as? ViewGroup)?.removeView(removed.webView)
        destroyWebView(removed.webView)

        if (tabs.isEmpty()) {
            val fresh = createTabOnMain()
            activeTabId = fresh.id
        } else if (activeTabId == tabId) {
            val nextIndex = index.coerceAtMost(tabs.lastIndex)
            activeTabId = tabs[nextIndex].id
        }
        mountActiveTabIfAttached()
        notifyUrlChanged(activeTab?.currentUrl)
        notifyUiState()
        return true
    }

    fun attachTo(container: ViewGroup) {
        mainHandler.post {
            if (closed) return@post
            attachedContainer = container
            ensureActiveTabOnMain()
            mountActiveTabIfAttached()
            notifyUiState()
        }
    }

    fun detachFrom(container: ViewGroup) {
        mainHandler.post {
            if (attachedContainer === container) {
                attachedContainer = null
            }
            for (tab in tabs) {
                if (tab.webView.parent === container) {
                    container.removeView(tab.webView)
                }
                applyHeadlessLayout(tab)
            }
            container.removeAllViews()
        }
    }

    fun loadUserUrl(raw: String) {
        mainHandler.post {
            if (closed) return@post
            val tab = ensureActiveTabOnMain()
            val url = normalizeUrl(raw)
            if (url.isBlank()) return@post
            tab.lastNavigationError = null
            tab.currentUrl = url
            tab.isLoading = true
            tab.progress = 10
            notifyUrlChanged(url)
            notifyUiState()
            tab.webView.loadUrl(url)
        }
    }

    fun userGoBack() {
        mainHandler.post {
            val tab = activeTab ?: return@post
            if (tab.webView.canGoBack()) {
                tab.lastNavigationError = null
                tab.webView.goBack()
                notifyUiState()
            }
        }
    }

    fun userGoForward() {
        mainHandler.post {
            val tab = activeTab ?: return@post
            if (tab.webView.canGoForward()) {
                tab.lastNavigationError = null
                tab.webView.goForward()
                notifyUiState()
            }
        }
    }

    fun userReload() {
        mainHandler.post {
            val tab = activeTab ?: return@post
            tab.lastNavigationError = null
            tab.isLoading = true
            tab.progress = 10
            notifyUiState()
            if (tab.currentUrl.isNotBlank() && tab.webView.url.isNullOrBlank()) {
                tab.webView.loadUrl(tab.currentUrl)
            } else {
                tab.webView.reload()
            }
        }
    }

    fun userStopLoading() {
        mainHandler.post {
            val tab = activeTab ?: return@post
            tab.webView.stopLoading()
            tab.isLoading = false
            tab.progress = 100
            notifyUiState()
        }
    }

    fun applySettingsToAllTabs() {
        mainHandler.post {
            if (closed) return@post
            val profile = settingsStore.userAgentProfile
            val newUa = settingsStore.resolvedUserAgent(profile)
            for (session in sessions.values) {
                for (tab in session.tabs) {
                    val uaChanged = tab.appliedUserAgent != newUa
                    tab.userAgentProfile = profile
                    tab.appliedUserAgent = newUa
                    tab.webView.settings.userAgentString = newUa
                    if (attachedContainer == null || session !== currentSession) {
                        applyHeadlessLayout(tab)
                    }
                    if (uaChanged && tab.currentUrl.isNotBlank() && tab.currentUrl != "about:blank") {
                        tab.lastNavigationError = null
                        tab.webView.reload()
                    }
                }
            }
            notifyUiState()
        }
    }

    private fun mountActiveTabIfAttached() {
        val container = attachedContainer ?: return
        val tab = activeTab ?: return
        val view = tab.webView
        if (view.parent !== container || container.childCount != 1) {
            (view.parent as? ViewGroup)?.removeView(view)
            container.removeAllViews()
            container.addView(
                view,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        view.requestFocus()
    }

    private fun notifyUiState() {
        val listener = uiListener ?: return
        val snapshot = tabs.map { it.toInfo() }
        listener.onStateChanged(snapshot, activeTabId)
    }

    private fun notifyUrlChanged(url: String?) {
        val value = url?.takeIf { it.isNotBlank() && it != "about:blank" } ?: return
        urlListener?.invoke(value)
    }

    // ── WebView lifecycle ───────────────────────────────────────────────

    private suspend fun ensureWebView(): WebView = withContext(Dispatchers.Main) {
        ensureActiveTabOnMain().webView
    }

    private fun ensureActiveTabOnMain(): TabState {
        activeTab?.let { return it }
        val tab = createTabOnMain()
        activeTabId = tab.id
        return tab
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTabOnMain(): TabState {
        val session = currentSession
        val profile = settingsStore.userAgentProfile
        val ua = settingsStore.resolvedUserAgent(profile)
        val view = WebView(context)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = false
            displayZoomControls = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = ua
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(view, true)
        }
        view.setBackgroundColor(Color.WHITE)

        val tabId = session.nextTabId++
        val tab = TabState(
            id = tabId,
            webView = view,
            userAgentProfile = profile,
            appliedUserAgent = ua
        )
        view.webViewClient = createWebViewClient(session, tabId)
        view.webChromeClient = createChromeClient(session, tabId)
        view.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            Toast.makeText(
                context,
                context.getString(R.string.browser_download_started),
                Toast.LENGTH_SHORT
            ).show()
            downloadStore.enqueueDownload(url, userAgent, contentDisposition, mimetype) { rec ->
                val msg = if (rec.status == BrowserDownloadStore.Status.COMPLETED) {
                    context.getString(R.string.browser_download_completed, rec.vmPath)
                } else {
                    context.getString(R.string.browser_download_failed, rec.error ?: "")
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
        applyHeadlessLayout(tab)
        session.tabs.add(tab)
        Log.i(TAG, "Created WebView tab #$tabId in session $activeSessionKey (${view.width}x${view.height})")
        return tab
    }

    private fun applyHeadlessLayout(tab: TabState) {
        val vp = settingsStore.resolvedViewportSize(tab.userAgentProfile)
        val width = if (vp != null) {
            (vp.width * density).roundToInt().coerceIn(200, MAX_HEADLESS_DIM_PX)
        } else {
            screenWidthPx
        }
        val height = if (vp != null) {
            (vp.height * density).roundToInt().coerceIn(200, MAX_HEADLESS_DIM_PX)
        } else {
            screenHeightPx
        }
        tab.webView.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        tab.webView.layout(0, 0, width, height)
    }

    private fun destroyWebView(view: WebView) {
        runCatching {
            view.stopLoading()
            view.loadUrl("about:blank")
            view.destroy()
        }
    }

    private fun tabFor(session: BrowserSession, tabId: Int): TabState? =
        session.tabs.firstOrNull { it.id == tabId }

    private fun createWebViewClient(session: BrowserSession, tabId: Int) = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val url = request?.url?.toString() ?: return false
            val scheme = runCatching { Uri.parse(url).scheme?.lowercase() }.getOrNull()
            if (scheme != null && scheme != "http" && scheme != "https") {
                Log.w(TAG, "Blocked non-http navigation: $url")
                return true
            }
            return false
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            val tab = tabFor(session, tabId) ?: return
            tab.lastNavigationError = null
            tab.isLoading = true
            tab.progress = 10
            if (!url.isNullOrBlank() && url != "about:blank") {
                tab.currentUrl = url
                if (session === currentSession && tab.id == activeTabId) notifyUrlChanged(url)
            }
            if (session === currentSession) notifyUiState()
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            val tab = tabFor(session, tabId) ?: return
            if (url.isNullOrBlank() || url == "about:blank") return
            tab.currentUrl = url
            val title = view?.title.orEmpty()
            if (title.isNotBlank()) tab.currentTitle = title
            tab.isLoading = false
            tab.progress = 100
            historyStore.record(url, tab.currentTitle)
            if (session === currentSession && tab.id == activeTabId) {
                notifyUrlChanged(url)
                pendingNavigation?.let { if (it.isActive) it.complete(true) }
                pendingNavigation = null
            }
            if (session === currentSession) notifyUiState()
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            if (request?.isForMainFrame != true) return
            val url = request.url?.toString().orEmpty()
            if (url == "about:blank") return
            val tab = tabFor(session, tabId) ?: return
            val desc = error?.description?.toString().orEmpty().ifBlank { "Load failed" }
            tab.lastNavigationError = "$desc (${error?.errorCode ?: -1})"
            tab.isLoading = false
            tab.progress = 100
            if (session === currentSession && tab.id == activeTabId) {
                pendingNavigation?.let { if (it.isActive) it.complete(false) }
                pendingNavigation = null
            }
            if (session === currentSession) notifyUiState()
        }

        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?
        ): Boolean {
            Log.e(TAG, "WebView renderer gone on tab #$tabId (crashed=${detail?.didCrash()})")
            if (session === currentSession && tabId == activeTabId) {
                pendingNavigation?.complete(false)
                pendingNavigation = null
            }
            val index = session.tabs.indexOfFirst { it.id == tabId }
            if (index >= 0) {
                val old = session.tabs.removeAt(index)
                (old.webView.parent as? ViewGroup)?.removeView(old.webView)
                runCatching { old.webView.destroy() }
                if (session === currentSession) {
                    if (session.tabs.isEmpty()) {
                        val fresh = createTabOnMain()
                        session.activeTabId = fresh.id
                    } else if (session.activeTabId == tabId) {
                        session.activeTabId = session.tabs[index.coerceAtMost(session.tabs.lastIndex)].id
                    }
                    mountActiveTabIfAttached()
                    notifyUiState()
                }
            } else {
                runCatching { view?.destroy() }
            }
            return true
        }
    }

    private fun createChromeClient(session: BrowserSession, tabId: Int) = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            val tab = tabFor(session, tabId) ?: return
            tab.progress = newProgress
            tab.isLoading = newProgress < 100
            if (session === currentSession) notifyUiState()
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            val tab = tabFor(session, tabId) ?: return
            if (!title.isNullOrBlank()) {
                tab.currentTitle = title
                if (tab.currentUrl.isNotBlank() && tab.currentUrl != "about:blank") {
                    historyStore.record(tab.currentUrl, title)
                }
                if (session === currentSession) notifyUiState()
            }
        }

        override fun onJsAlert(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult?
        ): Boolean {
            Log.i(TAG, "JS alert auto-confirmed: ${message?.take(200)}")
            result?.confirm()
            return true
        }

        override fun onJsConfirm(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult?
        ): Boolean {
            Log.i(TAG, "JS confirm auto-confirmed: ${message?.take(200)}")
            result?.confirm()
            return true
        }

        override fun onJsPrompt(
            view: WebView?,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult?
        ): Boolean {
            Log.i(TAG, "JS prompt auto-cancelled: ${message?.take(200)}")
            result?.cancel()
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            request?.deny()
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
        ) {
            callback?.invoke(origin, false, false)
        }
    }

    // ── Navigation ──────────────────────────────────────────────────────

    private suspend fun navigate(input: BrowserActionInput): BrowserResult {
        val raw = input.url ?: return BrowserResult.error("navigate requires 'url'")
        val url = normalizeUrl(raw)
        if (url.isBlank()) return BrowserResult.error("navigate requires a valid URL")
        activeTab?.lastNavigationError = null
        val loaded = loadUrlAndWait(url)
        delay(SETTLE_MS)
        return if (loaded) {
            val info = pageInfo()
            BrowserResult(
                text = "Navigated to ${info.url}\n${info.summary()}",
                pageUrl = info.url,
                pageTitle = info.title
            )
        } else {
            val suffix = activeTab?.lastNavigationError?.let { " ($it)" }.orEmpty()
            BrowserResult.error("Navigation failed or timed out: $url$suffix")
        }
    }

    private suspend fun loadUrlAndWait(url: String): Boolean = withContext(Dispatchers.Main) {
        val tab = activeTab ?: return@withContext false
        pendingNavigation?.complete(false)
        val deferred = CompletableDeferred<Boolean>()
        pendingNavigation = deferred
        tab.currentUrl = url
        tab.isLoading = true
        tab.progress = 10
        notifyUiState()
        tab.webView.loadUrl(url)
        val completed = withTimeoutOrNull(NAVIGATION_TIMEOUT_MS) { deferred.await() } ?: false
        if (pendingNavigation === deferred) pendingNavigation = null
        tab.isLoading = false
        notifyUiState()
        completed
    }

    private suspend fun history(action: BrowserAction): BrowserResult {
        val view = withContext(Dispatchers.Main) { webView }
            ?: return BrowserResult.error("Browser is not ready")
        val canNavigate = withContext(Dispatchers.Main) {
            when (action) {
                BrowserAction.GO_BACK -> view.canGoBack()
                BrowserAction.GO_FORWARD -> view.canGoForward()
                else -> false
            }
        }
        if (!canNavigate) {
            return BrowserResult.error(
                if (action == BrowserAction.GO_BACK) {
                    "Cannot go back: there is no previous page"
                } else {
                    "Cannot go forward: there is no next page"
                }
            )
        }
        withContext(Dispatchers.Main) {
            when (action) {
                BrowserAction.GO_BACK -> view.goBack()
                BrowserAction.GO_FORWARD -> view.goForward()
                else -> Unit
            }
        }
        settleAfterInteraction(HISTORY_SETTLE_MAX_MS)
        val verb = if (action == BrowserAction.GO_BACK) "Went back" else "Went forward"
        return BrowserResult(
            text = "$verb to ${currentUrl.ifBlank { "(unknown)" }}",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun reload(): BrowserResult {
        val view = withContext(Dispatchers.Main) { webView }
            ?: return BrowserResult.error("Browser is not ready")
        withContext(Dispatchers.Main) { view.reload() }
        settleAfterInteraction(HISTORY_SETTLE_MAX_MS)
        return BrowserResult(
            text = "Reloaded ${currentUrl.ifBlank { "(current page)" }}",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun setUserAgent(input: BrowserActionInput): BrowserResult {
        val rawInput = input.userAgent?.trim()
            ?: return BrowserResult.error("set_user_agent requires 'user_agent'")
        val normalized = rawInput.lowercase().replace('-', '_')
        val profile = when (normalized) {
            "desktop", "desktop_chrome", "desktop_safari" -> BrowserSettingsStore.UserAgentProfile.DESKTOP
            "mobile", "mobile_chrome", "mobile_safari" -> BrowserSettingsStore.UserAgentProfile.MOBILE
            else -> {
                settingsStore.customUserAgent = rawInput
                BrowserSettingsStore.UserAgentProfile.CUSTOM
            }
        }
        settingsStore.userAgentProfile = profile
        val ua = settingsStore.resolvedUserAgent(profile)
        withContext(Dispatchers.Main) {
            val tab = activeTab ?: return@withContext
            tab.userAgentProfile = profile
            tab.appliedUserAgent = ua
            tab.webView.settings.userAgentString = ua
            if (attachedContainer == null) {
                applyHeadlessLayout(tab)
            }
            notifyUiState()
        }
        if (currentUrl.isNotBlank() && currentUrl != "about:blank") {
            loadUrlAndWait(currentUrl)
            delay(SETTLE_MS)
        }
        return BrowserResult(
            text = "User agent set to ${profile.key}; the page was reloaded.",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun setViewport(input: BrowserActionInput): BrowserResult {
        if (input.reset) {
            settingsStore.setCustomViewport(0, 0)
        } else {
            val w = input.viewportWidth ?: return BrowserResult.error(
                "set_viewport requires 'viewport_width' and 'viewport_height', or 'reset=true'"
            )
            val h = input.viewportHeight ?: return BrowserResult.error(
                "set_viewport requires 'viewport_width' and 'viewport_height', or 'reset=true'"
            )
            if (w <= 0 || h <= 0) {
                return BrowserResult.error("viewport_width and viewport_height must be positive")
            }
            settingsStore.setCustomViewport(w, h)
        }
        withContext(Dispatchers.Main) {
            val tab = activeTab ?: return@withContext
            if (attachedContainer == null) {
                applyHeadlessLayout(tab)
            }
            notifyUiState()
        }
        val vp = settingsStore.resolvedViewportSize()
        val label = if (vp != null) "${vp.width}x${vp.height}" else "default (device screen)"
        return BrowserResult(
            text = "Viewport set to $label",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private fun setSearchEngine(input: BrowserActionInput): BrowserResult {
        val raw = input.searchEngine?.trim()?.lowercase()
            ?: return BrowserResult.error("set_search_engine requires 'search_engine' (baidu, google, or bing)")
        val engine = when (raw) {
            "baidu" -> BrowserSettingsStore.SearchEngine.BAIDU
            "google" -> BrowserSettingsStore.SearchEngine.GOOGLE
            "bing" -> BrowserSettingsStore.SearchEngine.BING
            else -> return BrowserResult.error("Unknown search_engine '$raw'. Use 'baidu', 'google', or 'bing'.")
        }
        settingsStore.searchEngine = engine
        return BrowserResult(
            text = "Search engine set to ${engine.key}",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private fun setHomepage(input: BrowserActionInput): BrowserResult {
        if (input.reset) {
            settingsStore.homepageProfile = BrowserSettingsStore.HomepageProfile.BAIDU
        } else {
            val rawUrl = input.url?.trim()?.takeIf { it.isNotEmpty() }
                ?: return BrowserResult.error("set_homepage requires 'url' ('baidu', 'wenxin', or a URL) or 'reset=true'")
            when (rawUrl.lowercase()) {
                "baidu" -> settingsStore.homepageProfile = BrowserSettingsStore.HomepageProfile.BAIDU
                "wenxin" -> settingsStore.homepageProfile = BrowserSettingsStore.HomepageProfile.WENXIN
                else -> {
                    settingsStore.customHomepage = rawUrl
                    settingsStore.homepageProfile = BrowserSettingsStore.HomepageProfile.CUSTOM
                }
            }
        }
        return BrowserResult(
            text = "Homepage set to ${settingsStore.homeUrl()}",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun goHome(): BrowserResult {
        val url = settingsStore.homeUrl()
        activeTab?.lastNavigationError = null
        val loaded = loadUrlAndWait(url)
        delay(SETTLE_MS)
        return if (loaded) {
            val info = pageInfo()
            BrowserResult(
                text = "Navigated to homepage ${info.url}\n${info.summary()}",
                pageUrl = info.url,
                pageTitle = info.title
            )
        } else {
            val suffix = activeTab?.lastNavigationError?.let { " ($it)" }.orEmpty()
            BrowserResult.error("Failed to open homepage $url$suffix")
        }
    }

    // ── AI Tab / Bookmark / History / Download actions ──────────────────

    private suspend fun aiNewTab(input: BrowserActionInput): BrowserResult {
        val createdId = withContext(Dispatchers.Main) {
            if (tabs.size >= MAX_TABS) return@withContext -1
            val tab = createTabOnMain()
            activeTabId = tab.id
            mountActiveTabIfAttached()
            notifyUiState()
            tab.id
        }
        if (createdId < 0) {
            return BrowserResult.error("Maximum tab limit ($MAX_TABS) reached")
        }
        val rawUrl = input.url?.trim()
        if (!rawUrl.isNullOrEmpty()) {
            val url = normalizeUrl(rawUrl)
            if (url.isNotBlank()) {
                loadUrlAndWait(url)
                delay(SETTLE_MS)
            }
        }
        return BrowserResult(
            text = "Opened new tab #$createdId (${currentUrl.ifBlank { "blank" }})",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun aiCloseTab(input: BrowserActionInput): BrowserResult {
        val targetId = input.tabId ?: activeTabId
        val closedOk = withContext(Dispatchers.Main) { closeTabOnMain(targetId) }
        if (!closedOk) {
            return BrowserResult.error("Tab #$targetId not found")
        }
        return BrowserResult(
            text = "Closed tab #$targetId; active tab is now #$activeTabId (${currentUrl.ifBlank { "blank" }})",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun aiListTabs(): BrowserResult {
        val snapshot = withContext(Dispatchers.Main) {
            tabs.map { it.toInfo() } to activeTabId
        }
        val (list, activeId) = snapshot
        val sb = StringBuilder("Open tabs (${list.size}/$MAX_TABS):")
        for (tab in list) {
            val marker = if (tab.id == activeId) " [ACTIVE]" else ""
            val title = tab.title.ifBlank { "(no title)" }
            val url = tab.url.ifBlank { "about:blank" }
            sb.append("\n- Tab #${tab.id}$marker: $title | $url")
        }
        return BrowserResult(
            text = sb.toString(),
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun aiSelectTab(input: BrowserActionInput): BrowserResult {
        val targetId = input.tabId ?: return BrowserResult.error("select_tab requires 'tab_id'")
        val found = withContext(Dispatchers.Main) {
            if (tabs.none { it.id == targetId }) return@withContext false
            activeTabId = targetId
            mountActiveTabIfAttached()
            notifyUrlChanged(activeTab?.currentUrl)
            notifyUiState()
            true
        }
        if (!found) return BrowserResult.error("Tab #$targetId not found")
        return BrowserResult(
            text = "Switched to tab #$targetId (${currentUrl.ifBlank { "blank" }})",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private fun aiAddBookmark(input: BrowserActionInput): BrowserResult {
        val targetUrl = input.url?.trim()?.takeIf { it.isNotEmpty() } ?: currentUrl
        if (targetUrl.isBlank() || targetUrl == "about:blank") {
            return BrowserResult.error("No page URL to bookmark")
        }
        val targetTitle = input.title?.trim()?.takeIf { it.isNotEmpty() } ?: currentTitle
        val saved = bookmarkStore.add(targetUrl, targetTitle)
            ?: return BrowserResult.error("Could not bookmark URL: $targetUrl")
        return BrowserResult(
            text = "Bookmarked: ${saved.title.ifBlank { saved.domain }} (${saved.url})",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private fun aiRemoveBookmark(input: BrowserActionInput): BrowserResult {
        val targetUrl = input.url?.trim()?.takeIf { it.isNotEmpty() } ?: currentUrl
        if (targetUrl.isBlank()) {
            return BrowserResult.error("remove_bookmark requires 'url' or an active page")
        }
        val removed = bookmarkStore.removeByUrl(targetUrl)
        return if (removed) {
            BrowserResult(
                text = "Removed bookmark: $targetUrl",
                pageUrl = currentUrl,
                pageTitle = currentTitle
            )
        } else {
            BrowserResult.error("Bookmark not found for $targetUrl")
        }
    }

    private fun aiListBookmarks(): BrowserResult {
        val list = bookmarkStore.all()
        if (list.isEmpty()) {
            return BrowserResult(
                text = "No bookmarks saved.",
                pageUrl = currentUrl,
                pageTitle = currentTitle
            )
        }
        val sb = StringBuilder("Bookmarks (${list.size}):")
        for (b in list.take(50)) {
            sb.append("\n- ${b.title.ifBlank { b.domain }} | ${b.url}")
        }
        return BrowserResult(
            text = sb.toString(),
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private fun aiGetHistory(): BrowserResult {
        val list = historyStore.allEntries()
        if (list.isEmpty()) {
            return BrowserResult(
                text = "No browsing history in the past 7 days.",
                pageUrl = currentUrl,
                pageTitle = currentTitle
            )
        }
        val sb = StringBuilder("Recent browsing history (${list.size} total, showing up to 30):")
        for (entry in list.take(30)) {
            sb.append("\n- ${entry.title.ifBlank { entry.domain }} | ${entry.url}")
        }
        return BrowserResult(
            text = sb.toString(),
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private fun aiClearHistory(): BrowserResult {
        historyStore.clearAll()
        return BrowserResult(
            text = "Cleared all browsing history.",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun aiDownloadFile(input: BrowserActionInput): BrowserResult {
        val rawUrl = input.url?.trim()?.takeIf { it.isNotEmpty() }
            ?: return BrowserResult.error("download_file requires 'url'")
        val url = normalizeUrl(rawUrl)
        val ua = withContext(Dispatchers.Main) { activeTab?.appliedUserAgent }
        val record = downloadStore.downloadBlocking(url, userAgent = ua)
        return if (record.status == BrowserDownloadStore.Status.COMPLETED) {
            BrowserResult(
                text = "Downloaded ${record.fileName} (${record.sizeBytes} bytes) to VM path ${record.vmPath}",
                pageUrl = currentUrl,
                pageTitle = currentTitle
            )
        } else {
            BrowserResult.error("Download failed for $url: ${record.error ?: "unknown error"}")
        }
    }

    private fun aiListDownloads(): BrowserResult {
        val list = downloadStore.all()
        if (list.isEmpty()) {
            return BrowserResult(
                text = "No downloaded files. Downloads are saved to /root/Downloads in the VM.",
                pageUrl = currentUrl,
                pageTitle = currentTitle
            )
        }
        val sb = StringBuilder("Downloads (${list.size}, VM dir: /root/Downloads):")
        for (r in list.take(30)) {
            sb.append("\n- ${r.fileName} | ${r.status.key} | ${r.sizeBytes} bytes | VM: ${r.vmPath}")
        }
        return BrowserResult(
            text = sb.toString(),
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase()
        if (lower.startsWith("http://")) return "https://" + trimmed.substring(7)
        if (lower.startsWith("https://")) return trimmed
        if (trimmed.contains("://")) {
            return settingsStore.searchUrlFor(trimmed)
        }
        val looksLikeHost = trimmed.contains('.') && !trimmed.contains(' ')
        return if (looksLikeHost) {
            "https://$trimmed"
        } else {
            settingsStore.searchUrlFor(trimmed)
        }
    }

    private suspend fun settleAfterInteraction(maxWaitMs: Long = 6_000L) {
        delay(ACTION_SETTLE_MS)
        var waited = 0L
        while (isLoading && waited < maxWaitMs) {
            delay(100)
            waited += 100
        }
        delay(250)
    }

    // ── Actions ─────────────────────────────────────────────────────────

    private suspend fun click(input: BrowserActionInput): BrowserResult {
        val selector = input.selector
        val imageX = input.coordinateX
        val imageY = input.coordinateY
        val tab = activeTab
        val script = when {
            !selector.isNullOrBlank() -> BrowserJs.click(selector)
            imageX != null && imageY != null -> {
                val info = pageInfo()
                val imgW = tab?.lastImageWidth ?: 0
                val imgH = tab?.lastImageHeight ?: 0
                val cssX = if (imgW > 0 && info.viewportWidth > 0) {
                    (imageX.toFloat() * info.viewportWidth / imgW).roundToInt()
                } else {
                    imageX
                }
                val cssY = if (imgH > 0 && info.viewportHeight > 0) {
                    (imageY.toFloat() * info.viewportHeight / imgH).roundToInt()
                } else {
                    imageY
                }
                BrowserJs.clickAt(cssX, cssY)
            }
            else -> return BrowserResult.error(
                "click requires 'selector' or both 'coordinate_x' and 'coordinate_y'"
            )
        }
        val outcome = runJs(script)
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        settleAfterInteraction()
        val obj = parseObject(outcome)
        val tag = obj?.optString("tag").orEmpty()
        val label = obj?.optString("text").orEmpty()
        return BrowserResult(
            text = "Clicked ${tag.ifBlank { "element" }}" +
                if (label.isNotBlank()) " \"${label.take(120)}\"" else "",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun type(input: BrowserActionInput): BrowserResult {
        val text = input.text ?: return BrowserResult.error("type requires 'text'")
        val outcome = runJs(BrowserJs.type(input.selector, text))
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        delay(200)
        settleAfterInteraction()
        return BrowserResult(
            text = "Typed ${text.length} characters" +
                input.selector?.let { " into $it" }.orEmpty(),
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun pressEnter(): BrowserResult {
        val outcome = runJs(BrowserJs.pressEnter())
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        settleAfterInteraction()
        val submitted = parseObject(outcome)?.optBoolean("submitted") == true
        return BrowserResult(
            text = if (submitted) {
                "Pressed Enter and submitted the form"
            } else {
                "Pressed Enter on the focused element"
            },
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun getText(input: BrowserActionInput): BrowserResult {
        val outcome = runJs(BrowserJs.getText(input.selector))
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        val obj = parseObject(outcome) ?: return BrowserResult.error("Could not read page text")
        val text = obj.optString("text").ifBlank { "(the page contains no visible text)" }
        val url = obj.optString("url").ifBlank { currentUrl }
        val title = obj.optString("title").ifBlank { currentTitle }
        return BrowserResult(
            text = buildString {
                append("Page text from ").append(url)
                if (title.isNotBlank()) append(" (").append(title).append(")")
                append(":\n")
                append(truncate(text, MAX_TEXT_CHARS))
            },
            pageUrl = url,
            pageTitle = title
        )
    }

    private suspend fun getReadable(): BrowserResult {
        val outcome = runJs(BrowserJs.getReadable())
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        val obj = parseObject(outcome) ?: return BrowserResult.error("Could not read page content")
        val text = obj.optString("text").ifBlank { "(the page contains no readable text)" }
        val url = obj.optString("url").ifBlank { currentUrl }
        val title = obj.optString("title").ifBlank { currentTitle }
        return BrowserResult(
            text = buildString {
                append("Readable content from ").append(url)
                if (title.isNotBlank()) append(" (").append(title).append(")")
                append(":\n")
                append(truncate(text, MAX_TEXT_CHARS))
            },
            pageUrl = url,
            pageTitle = title
        )
    }

    private suspend fun scroll(input: BrowserActionInput): BrowserResult {
        val direction = when (input.direction?.lowercase()) {
            null, "", "down" -> "down"
            "up" -> "up"
            else -> return BrowserResult.error("scroll direction must be 'up' or 'down'")
        }
        val amount = (input.amount ?: 500).coerceIn(50, 5_000)
        val outcome = runJs(BrowserJs.scroll(direction, amount, input.selector))
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        settleAfterInteraction()
        val obj = parseObject(outcome)
        val scrollY = obj?.optInt("scrollY") ?: 0
        val pageHeight = obj?.optInt("pageHeight") ?: 0
        return BrowserResult(
            text = "Scrolled $direction by $amount px (scrollY=$scrollY, pageHeight=$pageHeight)",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun getPageInfo(): BrowserResult {
        val info = pageInfo()
        return BrowserResult(
            text = info.summary(),
            pageUrl = info.url,
            pageTitle = info.title
        )
    }

    private suspend fun executeJs(input: BrowserActionInput): BrowserResult {
        val script = input.script
        if (script.isNullOrBlank()) {
            return BrowserResult.error("execute_js requires 'script'")
        }
        val outcome = runJs(BrowserJs.executeJs(script))
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        val result = parseObject(outcome)?.optString("result").orEmpty()
        return BrowserResult(
            text = "JavaScript result:\n${truncate(result.ifBlank { "undefined" }, MAX_JS_RESULT_CHARS)}",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun findElements(input: BrowserActionInput): BrowserResult {
        val outcome = runJs(BrowserJs.findElements(input.selector))
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        val obj = parseObject(outcome) ?: return BrowserResult.error("Could not inspect the page")
        val elements = obj.optJSONArray("elements") ?: JSONArray()
        if (elements.length() == 0) {
            return BrowserResult(
                text = "No visible interactive elements found. Try get_text, or inspect the DOM with execute_js.",
                pageUrl = currentUrl,
                pageTitle = currentTitle
            )
        }
        val sb = StringBuilder("Found ${elements.length()} interactive elements:")
        for (i in 0 until elements.length()) {
            val element = elements.optJSONObject(i) ?: continue
            sb.append("\n- <").append(element.optString("tag")).append(">")
            val label = element.optString("text")
            if (label.isNotBlank()) sb.append(" \"").append(label.take(100)).append("\"")
            sb.append(" | selector: ").append(element.optString("selector").take(300))
            val href = element.optString("href")
            if (href.isNotBlank()) sb.append(" | href: ").append(href.take(200))
            val type = element.optString("type")
            if (type.isNotBlank()) sb.append(" | type: ").append(type)
        }
        return BrowserResult(
            text = sb.toString(),
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun hover(input: BrowserActionInput): BrowserResult {
        val selector = input.selector
            ?: return BrowserResult.error("hover requires 'selector'")
        val outcome = runJs(BrowserJs.hover(selector))
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        settleAfterInteraction(2_000L)
        return BrowserResult(
            text = "Hovered over $selector",
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun waitForDomStable(input: BrowserActionInput): BrowserResult {
        val seconds = (input.timeoutSeconds ?: 10).coerceIn(1, 30)
        val outcome = runJs(BrowserJs.waitForDomStable(seconds * 1000), 35_000L)
        val error = errorFrom(outcome)
        if (error != null) return BrowserResult.error(error)
        val obj = parseObject(outcome)
        val stable = obj?.optBoolean("stable") == true
        val waited = obj?.optLong("waitedMs") ?: 0L
        return BrowserResult(
            text = if (stable) {
                "The DOM is stable after ${waited}ms"
            } else {
                "The DOM did not fully stabilize within ${seconds}s; continuing anyway"
            },
            success = stable,
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
    }

    private suspend fun screenshot(fullPage: Boolean): BrowserResult {
        val capture = captureScreenshot(fullPage)
            ?: return BrowserResult.error("Could not capture the page")
        activeTab?.apply {
            lastImageWidth = capture.width
            lastImageHeight = capture.height
        }
        val info = pageInfo()
        val text = buildString {
            append("Screenshot captured (")
            append(capture.width).append("x").append(capture.height)
            append(" px, full_page=").append(fullPage).append(")")
            if (capture.truncated) {
                append("; the page was taller than ")
                append(MAX_FULL_PAGE_HEIGHT_PX)
                append("px and was truncated")
            }
            append("\n").append(info.summary())
        }
        return BrowserResult(
            text = text,
            screenshotBase64 = Base64.encodeToString(capture.bytes, Base64.NO_WRAP),
            pageUrl = info.url,
            pageTitle = info.title
        )
    }

    // ── Snapshot / metadata ─────────────────────────────────────────────

    private suspend fun attachSnapshot(result: BrowserResult): BrowserResult {
        if (result.screenshotBase64 != null) return result
        val capture = captureScreenshot(false) ?: return result.copy(
            pageUrl = currentUrl,
            pageTitle = currentTitle
        )
        activeTab?.apply {
            lastImageWidth = capture.width
            lastImageHeight = capture.height
        }
        return result.copy(
            screenshotBase64 = Base64.encodeToString(capture.bytes, Base64.NO_WRAP),
            pageUrl = result.pageUrl ?: currentUrl,
            pageTitle = result.pageTitle ?: currentTitle
        )
    }

    private data class PageInfo(
        val url: String,
        val title: String,
        val viewportWidth: Int,
        val viewportHeight: Int,
        val pageWidth: Int,
        val pageHeight: Int,
        val scrollX: Int,
        val scrollY: Int
    ) {
        fun summary(): String = buildString {
            append("URL: ").append(url.ifBlank { "(unknown)" })
            if (title.isNotBlank()) append("\nTitle: ").append(title.take(300))
            if (viewportWidth > 0 || viewportHeight > 0) {
                append("\nViewport: ").append(viewportWidth).append("x").append(viewportHeight)
                append(" CSS px")
            }
            if (pageWidth > 0 || pageHeight > 0) {
                append("\nPage size: ").append(pageWidth).append("x").append(pageHeight)
            }
            append("\nScroll position: (").append(scrollX).append(", ").append(scrollY).append(")")
        }
    }

    private suspend fun pageInfo(): PageInfo {
        val obj = parseObject(runJs(BrowserJs.pageInfo()))
        return PageInfo(
            url = obj?.optString("url").orEmpty().ifBlank { currentUrl },
            title = obj?.optString("title").orEmpty().ifBlank { currentTitle },
            viewportWidth = obj?.optInt("viewportWidth") ?: 0,
            viewportHeight = obj?.optInt("viewportHeight") ?: 0,
            pageWidth = obj?.optInt("pageWidth") ?: 0,
            pageHeight = obj?.optInt("pageHeight") ?: 0,
            scrollX = obj?.optInt("scrollX") ?: 0,
            scrollY = obj?.optInt("scrollY") ?: 0
        )
    }

    private data class Capture(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val truncated: Boolean
    )

    private suspend fun captureScreenshot(fullPage: Boolean): Capture? {
        var bitmap: Bitmap? = null
        var width = 0
        var height = 0
        var truncated = false

        withContext(Dispatchers.Main) {
            val view = webView ?: return@withContext
            width = view.width.takeIf { it > 0 } ?: screenWidthPx
            height = view.height.takeIf { it > 0 } ?: screenHeightPx
            val cssDensity = density

            var scrollX = 0
            var scrollY = 0
            val scrollRaw = evaluateJavascriptOnMain(BrowserJs.scrollPosition())
            parseObject(scrollRaw)?.let {
                scrollX = it.optInt("x")
                scrollY = it.optInt("y")
            }

            var restoreHeight = false
            if (fullPage) {
                val cssHeight = evaluateJavascriptOnMain(BrowserJs.documentHeightCss())
                    ?.toDoubleOrNull() ?: 0.0
                val desired = (cssHeight * cssDensity).toInt()
                if (desired > height) {
                    height = desired.coerceAtMost(MAX_FULL_PAGE_HEIGHT_PX)
                    truncated = desired > MAX_FULL_PAGE_HEIGHT_PX
                    evaluateJavascriptOnMain(BrowserJs.scrollTo(0, 0))
                    view.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                    )
                    view.layout(0, 0, width, height)
                    delay(250)
                    restoreHeight = true
                    scrollX = 0
                    scrollY = 0
                }
            }

            try {
                val shot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(shot)
                canvas.drawColor(Color.WHITE)
                if (!fullPage) {
                    val offsetX = if (view.scrollX != 0) {
                        view.scrollX.toFloat()
                    } else {
                        scrollX * cssDensity
                    }
                    val offsetY = if (view.scrollY != 0) {
                        view.scrollY.toFloat()
                    } else {
                        scrollY * cssDensity
                    }
                    if (offsetX != 0f || offsetY != 0f) {
                        canvas.translate(-offsetX, -offsetY)
                    }
                }
                view.draw(canvas)
                bitmap = shot
            } finally {
                if (restoreHeight) {
                    val restoreHeightPx = (view.parent as? View)?.height
                        ?.takeIf { it > 0 }
                        ?: screenHeightPx
                    view.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(restoreHeightPx, View.MeasureSpec.EXACTLY)
                    )
                    view.layout(0, 0, width, restoreHeightPx)
                    evaluateJavascriptOnMain(BrowserJs.scrollTo(scrollX, scrollY))
                }
            }
        }

        val shot = bitmap ?: return null
        val encoded = withContext(Dispatchers.Default) { encodeJpeg(shot, width, height) }
        return Capture(encoded.bytes, encoded.width, encoded.height, truncated)
    }

    private data class EncodedJpeg(val bytes: ByteArray, val width: Int, val height: Int)

    private fun encodeJpeg(bitmap: Bitmap, width: Int, height: Int): EncodedJpeg {
        val longest = max(width, height)
        val scaled = if (longest > MAX_IMAGE_DIMENSION) {
            val ratio = MAX_IMAGE_DIMENSION.toFloat() / longest
            Bitmap.createScaledBitmap(
                bitmap,
                (width * ratio).roundToInt().coerceAtLeast(1),
                (height * ratio).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        val result = EncodedJpeg(out.toByteArray(), scaled.width, scaled.height)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        return result
    }

    // ── JavaScript plumbing ─────────────────────────────────────────────

    private suspend fun runJs(script: String, timeoutMs: Long = JS_TIMEOUT_MS): String? =
        withContext(Dispatchers.Main) {
            evaluateJavascriptOnMain(script, timeoutMs)
        }

    private suspend fun evaluateJavascriptOnMain(
        script: String,
        timeoutMs: Long = JS_TIMEOUT_MS
    ): String? {
        val view = webView ?: return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                view.evaluateJavascript(script) { value ->
                    if (continuation.isActive) {
                        continuation.resume(unwrapJavascriptValue(value))
                    }
                }
            }
        }
    }

    private fun unwrapJavascriptValue(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return try {
            when (val value = JSONTokener(raw).nextValue()) {
                is String -> value
                else -> raw
            }
        } catch (_: Exception) {
            raw
        }
    }

    private fun parseObject(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    private fun errorFrom(raw: String?): String? {
        val error = parseObject(raw)?.optString("error").orEmpty()
        return error.ifBlank { null }
    }

    private fun truncate(text: String, maxChars: Int): String =
        if (text.length <= maxChars) text else text.take(maxChars) + "\n…[truncated]"
}
