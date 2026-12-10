package ai.sillygirl.browser

/**
 * Actions exposed by the built-in WebView browser.
 *
 * The model invokes them through `phone_action` with
 * `action_type = "browser_use"` and `browser_action = <one of these values>`.
 */
enum class BrowserAction(val value: String) {
    NAVIGATE("navigate"),
    SCREENSHOT("screenshot"),
    CLICK("click"),
    TYPE("type"),
    PRESS_ENTER("press_enter"),
    GET_TEXT("get_text"),
    GET_READABLE("get_readable"),
    SCROLL("scroll"),
    GET_PAGE_INFO("get_page_info"),
    EXECUTE_JS("execute_js"),
    FIND_ELEMENTS("find_elements"),
    HOVER("hover"),
    WAIT_FOR_DOM_STABLE("wait_for_dom_stable"),
    GO_BACK("go_back"),
    GO_FORWARD("go_forward"),
    RELOAD("reload"),
    SET_USER_AGENT("set_user_agent"),
    SET_VIEWPORT("set_viewport"),
    SET_SEARCH_ENGINE("set_search_engine"),
    SET_HOMEPAGE("set_homepage"),
    GO_HOME("go_home"),
    NEW_TAB("new_tab"),
    CLOSE_TAB("close_tab"),
    LIST_TABS("list_tabs"),
    SELECT_TAB("select_tab"),
    ADD_BOOKMARK("add_bookmark"),
    REMOVE_BOOKMARK("remove_bookmark"),
    LIST_BOOKMARKS("list_bookmarks"),
    GET_HISTORY("get_history"),
    CLEAR_HISTORY("clear_history"),
    DOWNLOAD_FILE("download_file"),
    LIST_DOWNLOADS("list_downloads");

    companion object {
        private val byValue = entries.associateBy { it.value }

        fun fromString(value: String?): BrowserAction? =
            byValue[value?.trim()?.lowercase().orEmpty()]

        val allValues: List<String> = entries.map { it.value }
    }
}

/**
 * Parsed arguments for one browser action. Fields mirror the JSON schema sent
 * to the model; unused fields stay null.
 */
data class BrowserActionInput(
    val action: BrowserAction,
    val url: String? = null,
    val selector: String? = null,
    val text: String? = null,
    val coordinateX: Int? = null,
    val coordinateY: Int? = null,
    val direction: String? = null,
    val amount: Int? = null,
    val script: String? = null,
    val userAgent: String? = null,
    val fullPage: Boolean = false,
    val timeoutSeconds: Int? = null,
    val tabId: Int? = null,
    val viewportWidth: Int? = null,
    val viewportHeight: Int? = null,
    val reset: Boolean = false,
    val searchEngine: String? = null,
    val title: String? = null
) {
    companion object {
        /**
         * Accepts both `browser_action` (preferred) and `action`, so a model
         * that follows the OpenMinis-style schema still works.
         */
        fun fromMap(map: Map<String, Any?>): BrowserActionInput? {
            val action = BrowserAction.fromString(map["browser_action"] as? String)
                ?: BrowserAction.fromString(map["action"] as? String)
                ?: return null
            return BrowserActionInput(
                action = action,
                url = (map["url"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                selector = (map["selector"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                text = map["text"] as? String,
                coordinateX = intValue(map["coordinate_x"]) ?: intValue(map["x"]),
                coordinateY = intValue(map["coordinate_y"]) ?: intValue(map["y"]),
                direction = (map["direction"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                amount = intValue(map["amount"]),
                script = map["script"] as? String,
                userAgent = (map["user_agent"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                fullPage = booleanValue(map["full_page"]),
                timeoutSeconds = intValue(map["timeout_seconds"]),
                tabId = intValue(map["tab_id"]),
                viewportWidth = intValue(map["viewport_width"]),
                viewportHeight = intValue(map["viewport_height"]),
                reset = booleanValue(map["reset"]),
                searchEngine = (map["search_engine"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                title = (map["title"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            )
        }

        private fun booleanValue(value: Any?): Boolean = when (value) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            is String -> value.equals("true", ignoreCase = true) ||
                value.equals("1", ignoreCase = true)
            else -> false
        }

        private fun intValue(value: Any?): Int? = when (value) {
            is Number -> value.toInt()
            is List<*> -> (value.firstOrNull() as? Number)?.toInt()
            else -> null
        }
    }
}

/** Result of one browser action, including the screenshot shown to the model. */
data class BrowserResult(
    val text: String,
    val success: Boolean = true,
    /** Base64 JPEG of the page after the action, when capture succeeded. */
    val screenshotBase64: String? = null,
    val pageUrl: String? = null,
    val pageTitle: String? = null
) {
    companion object {
        fun error(message: String, screenshotBase64: String? = null): BrowserResult =
            BrowserResult(
                text = if (message.startsWith("Error:", ignoreCase = true)) {
                    message
                } else {
                    "Error: $message"
                },
                success = false,
                screenshotBase64 = screenshotBase64
            )
    }
}
