package ai.sillygirl.mcp

import android.util.Log
import ai.sillygirl.browser.BrowserAction
import ai.sillygirl.browser.BrowserActionInput
import ai.sillygirl.browser.BrowserResult
import ai.sillygirl.browser.WebViewBrowser
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Lightweight `127.0.0.1` Streamable HTTP MCP Server exposing [WebViewBrowser]
 * to the Alpine Linux VM (`minis-mcp-cli` / Python / Coding Agents).
 */
class BrowserMcpServer(private val browser: WebViewBrowser) {

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private var acceptThread: Thread? = null
    private var workers: ExecutorService? = null

    val authToken: String = generateToken()
    val port: Int
        get() = serverSocket?.localPort ?: 0
    val isRunning: Boolean
        get() = running && serverSocket != null

    fun endpointUrl(): String = "http://127.0.0.1:$port/mcp"

    fun toolNames(): List<String> = TOOLS.map { it.name }

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        return try {
            val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            running = true
            val pool = Executors.newCachedThreadPool()
            workers = pool
            acceptThread = Thread({
                while (running) {
                    try {
                        val client = socket.accept()
                        pool.execute { handleClient(client) }
                    } catch (e: Exception) {
                        if (running) Log.w(TAG, "Accept error: ${e.message}")
                    }
                }
            }, "BrowserMcpServer-accept").apply { start() }
            Log.i(TAG, "Started BrowserMcpServer at ${endpointUrl()}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start BrowserMcpServer", e)
            stop()
            false
        }
    }

    @Synchronized
    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { workers?.shutdownNow() }
        workers = null
        acceptThread = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 30_000
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            if (method == "GET" && path == "/health") {
                writeHttpResponse(output, 200, "OK", """{"status":"ok"}""")
                return
            }

            val auth = headers["authorization"].orEmpty()
            if (auth != "Bearer $authToken") {
                writeHttpResponse(output, 401, "Unauthorized", """{"error":"Unauthorized"}""")
                return
            }

            if (path != "/mcp" || method != "POST") {
                writeHttpResponse(output, 404, "Not Found", """{"error":"Not Found"}""")
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val bodyBytes = readFixedBytes(input, contentLength)
            val bodyText = bodyBytes.toString(Charsets.UTF_8)

            val responseJson = handleJsonRpc(bodyText)
            if (responseJson == null) {
                writeHttpResponse(output, 202, "Accepted", "")
            } else {
                writeHttpResponse(output, 200, "OK", responseJson)
            }
        }
    }

    private fun handleJsonRpc(raw: String): String? {
        val req = runCatching { JSONObject(raw) }.getOrNull()
            ?: return jsonRpcError(JSONObject.NULL, -32700, "Parse error")
        val id = req.opt("id")
        val method = req.optString("method")
        val params = req.optJSONObject("params") ?: JSONObject()

        // Notifications have no id or start with notifications/
        if (method.startsWith("notifications/")) {
            return null
        }

        return when (method) {
            "initialize" -> jsonRpcResult(id, JSONObject().apply {
                put("protocolVersion", "2024-11-05")
                put("capabilities", JSONObject().put("tools", JSONObject()))
                put("serverInfo", JSONObject().apply {
                    put("name", "opencyvis-browser")
                    put("version", "1.0.0")
                })
            })
            "ping" -> jsonRpcResult(id, JSONObject())
            "tools/list" -> {
                val arr = JSONArray()
                for (tool in TOOLS) {
                    arr.put(JSONObject().apply {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("inputSchema", tool.schema)
                    })
                }
                jsonRpcResult(id, JSONObject().put("tools", arr))
            }
            "tools/call" -> {
                val toolName = params.optString("name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                val result = callTool(toolName, args)
                jsonRpcResult(id, result)
            }
            else -> jsonRpcError(id ?: JSONObject.NULL, -32601, "Method not found: $method")
        }
    }

    private fun callTool(toolName: String, args: JSONObject): JSONObject {
        val input = mapToolToActionInput(toolName, args)
            ?: return mcpToolError("Unknown tool or invalid arguments for '$toolName'")
        val result = runBlocking { browser.execute(input) }
        return toMcpToolResult(result)
    }

    private fun mapToolToActionInput(toolName: String, args: JSONObject): BrowserActionInput? {
        fun str(key: String): String? = args.optString(key).trim().takeIf { it.isNotEmpty() }
        fun optInt(key: String): Int? = if (args.has(key) && !args.isNull(key)) args.optInt(key) else null

        return when (toolName) {
            "browser_navigate" -> BrowserActionInput(
                action = BrowserAction.NAVIGATE,
                url = str("url")
            )
            "browser_screenshot" -> BrowserActionInput(
                action = BrowserAction.SCREENSHOT,
                fullPage = args.optBoolean("full_page", false)
            )
            "browser_click" -> BrowserActionInput(
                action = BrowserAction.CLICK,
                selector = str("selector"),
                coordinateX = optInt("coordinate_x"),
                coordinateY = optInt("coordinate_y")
            )
            "browser_type" -> BrowserActionInput(
                action = BrowserAction.TYPE,
                text = args.optString("text", ""),
                selector = str("selector")
            )
            "browser_get_text" -> BrowserActionInput(
                action = if (args.optBoolean("readable", false)) {
                    BrowserAction.GET_READABLE
                } else {
                    BrowserAction.GET_TEXT
                },
                selector = str("selector")
            )
            "browser_scroll" -> BrowserActionInput(
                action = BrowserAction.SCROLL,
                direction = str("direction") ?: "down",
                amount = optInt("amount"),
                selector = str("selector")
            )
            "browser_execute_js" -> BrowserActionInput(
                action = BrowserAction.EXECUTE_JS,
                script = str("script")
            )
            "browser_tabs" -> {
                val op = str("action")?.lowercase() ?: "list"
                val action = when (op) {
                    "new" -> BrowserAction.NEW_TAB
                    "select" -> BrowserAction.SELECT_TAB
                    "close" -> BrowserAction.CLOSE_TAB
                    else -> BrowserAction.LIST_TABS
                }
                BrowserActionInput(action = action, url = str("url"), tabId = optInt("tab_id"))
            }
            "browser_bookmarks" -> {
                val op = str("action")?.lowercase() ?: "list"
                val action = when (op) {
                    "add" -> BrowserAction.ADD_BOOKMARK
                    "remove" -> BrowserAction.REMOVE_BOOKMARK
                    else -> BrowserAction.LIST_BOOKMARKS
                }
                BrowserActionInput(action = action, url = str("url"), title = str("title"))
            }
            "browser_history" -> {
                val op = str("action")?.lowercase() ?: "get"
                val action = if (op == "clear") BrowserAction.CLEAR_HISTORY else BrowserAction.GET_HISTORY
                BrowserActionInput(action = action)
            }
            "browser_download" -> {
                val op = str("action")?.lowercase() ?: "download"
                val action = if (op == "list") BrowserAction.LIST_DOWNLOADS else BrowserAction.DOWNLOAD_FILE
                BrowserActionInput(action = action, url = str("url"))
            }
            "browser_settings" -> {
                val ua = str("user_agent")
                val se = str("search_engine")
                val hp = str("homepage")
                val vw = optInt("viewport_width")
                val vh = optInt("viewport_height")
                val resetVp = args.optBoolean("reset_viewport", false)
                when {
                    ua != null -> BrowserActionInput(action = BrowserAction.SET_USER_AGENT, userAgent = ua)
                    se != null -> BrowserActionInput(action = BrowserAction.SET_SEARCH_ENGINE, searchEngine = se)
                    hp != null -> BrowserActionInput(action = BrowserAction.SET_HOMEPAGE, url = hp)
                    vw != null || vh != null || resetVp -> BrowserActionInput(
                        action = BrowserAction.SET_VIEWPORT,
                        viewportWidth = vw,
                        viewportHeight = vh,
                        reset = resetVp
                    )
                    else -> BrowserActionInput(action = BrowserAction.GET_PAGE_INFO)
                }
            }
            else -> null
        }
    }

    private fun toMcpToolResult(result: BrowserResult): JSONObject {
        val content = JSONArray()
        content.put(JSONObject().apply {
            put("type", "text")
            put("text", result.text)
        })
        if (!result.screenshotBase64.isNullOrBlank()) {
            content.put(JSONObject().apply {
                put("type", "image")
                put("data", result.screenshotBase64)
                put("mimeType", "image/jpeg")
            })
        }
        return JSONObject().apply {
            put("content", content)
            put("isError", !result.success)
        }
    }

    private fun mcpToolError(message: String): JSONObject = JSONObject().apply {
        put("content", JSONArray().put(JSONObject().apply {
            put("type", "text")
            put("text", message)
        }))
        put("isError", true)
    }

    private fun jsonRpcResult(id: Any?, result: JSONObject): String =
        JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id ?: JSONObject.NULL)
            put("result", result)
        }.toString()

    private fun jsonRpcError(id: Any?, code: Int, message: String): String =
        JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id ?: JSONObject.NULL)
            put("error", JSONObject().apply {
                put("code", code)
                put("message", message)
            })
        }.toString()

    private fun writeHttpResponse(out: OutputStream, code: Int, reason: String, body: String) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        out.write(header)
        if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
        }
        return buf.toString(Charsets.UTF_8.name())
    }

    private fun readFixedBytes(input: InputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }

    private fun generateToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private data class McpToolDef(
        val name: String,
        val description: String,
        val schema: JSONObject
    )

    companion object {
        private const val TAG = "BrowserMcpServer"

        private fun schema(props: Map<String, JSONObject>, required: List<String> = emptyList()): JSONObject =
            JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    props.forEach { (k, v) -> put(k, v) }
                })
                if (required.isNotEmpty()) {
                    put("required", JSONArray().apply { required.forEach { put(it) } })
                }
            }

        private fun prop(type: String, desc: String): JSONObject =
            JSONObject().put("type", type).put("description", desc)

        private val TOOLS = listOf(
            McpToolDef(
                "browser_navigate",
                "Navigate the active browser tab to a URL or search query.",
                schema(mapOf("url" to prop("string", "URL or search query")), listOf("url"))
            ),
            McpToolDef(
                "browser_screenshot",
                "Capture a JPEG screenshot of the current browser page.",
                schema(mapOf("full_page" to prop("boolean", "Capture entire scrollable page")))
            ),
            McpToolDef(
                "browser_click",
                "Click an element by CSS selector or screenshot coordinates.",
                schema(mapOf(
                    "selector" to prop("string", "CSS selector"),
                    "coordinate_x" to prop("integer", "X pixel in last screenshot"),
                    "coordinate_y" to prop("integer", "Y pixel in last screenshot")
                ))
            ),
            McpToolDef(
                "browser_type",
                "Type text into an input element or focused element.",
                schema(mapOf(
                    "text" to prop("string", "Text to type"),
                    "selector" to prop("string", "Optional CSS selector")
                ), listOf("text"))
            ),
            McpToolDef(
                "browser_get_text",
                "Extract visible text or readable article content from the page.",
                schema(mapOf(
                    "selector" to prop("string", "Optional CSS selector"),
                    "readable" to prop("boolean", "Extract main readable article content")
                ))
            ),
            McpToolDef(
                "browser_scroll",
                "Scroll the page or a container up or down.",
                schema(mapOf(
                    "direction" to prop("string", "'up' or 'down'"),
                    "amount" to prop("integer", "Scroll distance in px"),
                    "selector" to prop("string", "Optional CSS selector")
                ))
            ),
            McpToolDef(
                "browser_execute_js",
                "Execute JavaScript on the current page (supports top-level await/return).",
                schema(mapOf("script" to prop("string", "JavaScript source")), listOf("script"))
            ),
            McpToolDef(
                "browser_tabs",
                "List, open, select, or close browser tabs.",
                schema(mapOf(
                    "action" to prop("string", "'list', 'new', 'select', or 'close'"),
                    "url" to prop("string", "Optional URL when action='new'"),
                    "tab_id" to prop("integer", "Tab ID when action='select' or 'close'")
                ))
            ),
            McpToolDef(
                "browser_bookmarks",
                "List, add, or remove browser bookmarks.",
                schema(mapOf(
                    "action" to prop("string", "'list', 'add', or 'remove'"),
                    "url" to prop("string", "Optional URL"),
                    "title" to prop("string", "Optional bookmark title")
                ))
            ),
            McpToolDef(
                "browser_history",
                "Get or clear browsing history.",
                schema(mapOf("action" to prop("string", "'get' or 'clear'")))
            ),
            McpToolDef(
                "browser_download",
                "Download a URL into VM /root/Downloads or list downloaded files.",
                schema(mapOf(
                    "action" to prop("string", "'download' or 'list'"),
                    "url" to prop("string", "URL to download when action='download'")
                ))
            ),
            McpToolDef(
                "browser_settings",
                "Configure browser User-Agent, viewport, search engine, or homepage.",
                schema(mapOf(
                    "user_agent" to prop("string", "'mobile', 'desktop', or custom UA"),
                    "viewport_width" to prop("integer", "Custom viewport width"),
                    "viewport_height" to prop("integer", "Custom viewport height"),
                    "reset_viewport" to prop("boolean", "Reset viewport to UA default"),
                    "search_engine" to prop("string", "'baidu', 'google', or 'bing'"),
                    "homepage" to prop("string", "'baidu', 'wenxin', or custom URL")
                ))
            )
        )
    }
}
