package ai.sillygirl.mcp

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Manages MCP (Model Context Protocol) server configurations in
 * `/var/sillygirl/mcp-servers/servers.json`, shared between the App UI,
 * the built-in [BrowserMcpServer], and the Alpine Linux VM.
 */
class McpServerStore(context: Context) {

    enum class TransportType { HTTP, STDIO }

    data class ServerConfig(
        val name: String,
        val enabled: Boolean = true,
        val builtin: Boolean = false,
        val note: String = "",
        val url: String = "",
        val headers: Map<String, String> = emptyMap(),
        val command: String = "",
        val args: List<String> = emptyList(),
        val env: Map<String, String> = emptyMap(),
        val cachedTools: List<String> = emptyList()
    ) {
        val transportType: TransportType
            get() = if (url.isNotBlank()) TransportType.HTTP else TransportType.STDIO
    }

    private val appContext = context.applicationContext
    private val serversFile: File by lazy {
        val dir = File(appContext.filesDir, "alpine-rootfs/var/sillygirl/mcp-servers")
        dir.mkdirs()
        File(dir, "servers.json")
    }
    private val lock = Any()
    private val servers = linkedMapOf<String, ServerConfig>()

    private val httpClient: OkHttpClient by lazy {
        ai.sillygirl.network.HttpClientProvider.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    init {
        load()
    }

    fun allServers(): List<ServerConfig> = synchronized(lock) {
        servers.values.sortedWith(
            compareByDescending<ServerConfig> { it.builtin }.thenBy { it.name.lowercase() }
        )
    }

    fun getServer(name: String): ServerConfig? = synchronized(lock) { servers[name] }

    fun isBuiltinBrowserEnabled(): Boolean = synchronized(lock) {
        servers[BUILTIN_BROWSER_NAME]?.enabled ?: true
    }

    fun syncBuiltinBrowser(url: String, token: String, tools: List<String>) {
        synchronized(lock) {
            val existing = servers[BUILTIN_BROWSER_NAME]
            val updated = ServerConfig(
                name = BUILTIN_BROWSER_NAME,
                enabled = existing?.enabled ?: true,
                builtin = true,
                note = existing?.note?.ifBlank { DEFAULT_BROWSER_NOTE } ?: DEFAULT_BROWSER_NOTE,
                url = url,
                headers = mapOf("Authorization" to "Bearer $token"),
                cachedTools = tools
            )
            servers[BUILTIN_BROWSER_NAME] = updated
            saveLocked()
        }
    }

    fun upsertServer(config: ServerConfig) {
        val cleanName = config.name.trim()
        if (cleanName.isEmpty()) return
        synchronized(lock) {
            val existing = servers[cleanName]
            servers[cleanName] = config.copy(
                name = cleanName,
                builtin = existing?.builtin ?: config.builtin
            )
            saveLocked()
        }
    }

    fun setEnabled(name: String, enabled: Boolean): Boolean {
        synchronized(lock) {
            val existing = servers[name] ?: return false
            servers[name] = existing.copy(enabled = enabled)
            saveLocked()
            return true
        }
    }

    fun deleteServer(name: String): Boolean {
        synchronized(lock) {
            val existing = servers[name] ?: return false
            if (existing.builtin) return false
            servers.remove(name)
            saveLocked()
            return true
        }
    }

    fun updateCachedTools(name: String, tools: List<String>) {
        synchronized(lock) {
            val existing = servers[name] ?: return
            servers[name] = existing.copy(cachedTools = tools)
            saveLocked()
        }
    }

    /**
     * Probe an HTTP MCP server (`initialize` + `tools/list`) to verify
     * connectivity and return its advertised tool names.
     */
    suspend fun testHttpConnection(config: ServerConfig): Result<List<String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = config.url.trim()
                require(url.startsWith("http://") || url.startsWith("https://")) {
                    "Only HTTP/HTTPS MCP URLs can be probed directly"
                }
                val initBody = JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", 1)
                    put("method", "initialize")
                    put("params", JSONObject().apply {
                        put("protocolVersion", "2024-11-05")
                        put("capabilities", JSONObject())
                        put("clientInfo", JSONObject().apply {
                            put("name", "opencyvis-phone")
                            put("version", "1.0.0")
                        })
                    })
                }
                postJsonRpc(url, config.headers, initBody)

                val listBody = JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", 2)
                    put("method", "tools/list")
                    put("params", JSONObject())
                }
                val resp = postJsonRpc(url, config.headers, listBody)
                val toolsArr = resp.optJSONObject("result")?.optJSONArray("tools") ?: JSONArray()
                val names = mutableListOf<String>()
                for (i in 0 until toolsArr.length()) {
                    val toolName = toolsArr.optJSONObject(i)?.optString("name").orEmpty()
                    if (toolName.isNotBlank()) names.add(toolName)
                }
                updateCachedTools(config.name, names)
                names
            }
        }

    private fun postJsonRpc(
        url: String,
        headers: Map<String, String>,
        payload: JSONObject
    ): JSONObject {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(mediaType))
            .header("Accept", "application/json, text/event-stream")
        for ((k, v) in headers) {
            if (k.isNotBlank()) reqBuilder.header(k, v)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}: ${raw.take(200)}")
            }
            // Handle either direct JSON or SSE `data: {...}` framing
            val jsonText = if (raw.trimStart().startsWith("{")) {
                raw
            } else {
                raw.lines()
                    .firstOrNull { it.startsWith("data:") }
                    ?.removePrefix("data:")
                    ?.trim()
                    ?: raw
            }
            val parsed = JSONObject(jsonText)
            parsed.optJSONObject("error")?.let { err ->
                throw IllegalStateException(err.optString("message", "MCP error"))
            }
            return parsed
        }
    }

    private fun load() {
        if (!serversFile.exists()) return
        synchronized(lock) {
            runCatching {
                val root = JSONObject(serversFile.readText())
                val map = root.optJSONObject("mcpServers") ?: return@runCatching
                servers.clear()
                val keys = map.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val obj = map.optJSONObject(name) ?: continue
                    val headers = mutableMapOf<String, String>()
                    obj.optJSONObject("headers")?.let { hObj ->
                        val hk = hObj.keys()
                        while (hk.hasNext()) {
                            val k = hk.next()
                            headers[k] = hObj.optString(k)
                        }
                    }
                    val args = mutableListOf<String>()
                    obj.optJSONArray("args")?.let { arr ->
                        for (i in 0 until arr.length()) args.add(arr.optString(i))
                    }
                    val env = mutableMapOf<String, String>()
                    obj.optJSONObject("env")?.let { eObj ->
                        val ek = eObj.keys()
                        while (ek.hasNext()) {
                            val k = ek.next()
                            env[k] = eObj.optString(k)
                        }
                    }
                    val cachedTools = mutableListOf<String>()
                    obj.optJSONArray("cachedTools")?.let { arr ->
                        for (i in 0 until arr.length()) cachedTools.add(arr.optString(i))
                    }
                    servers[name] = ServerConfig(
                        name = name,
                        enabled = obj.optBoolean("enabled", true),
                        builtin = obj.optBoolean("builtin", name == BUILTIN_BROWSER_NAME),
                        note = obj.optString("note"),
                        url = obj.optString("url"),
                        headers = headers,
                        command = obj.optString("command"),
                        args = args,
                        env = env,
                        cachedTools = cachedTools
                    )
                }
            }.onFailure {
                Log.w(TAG, "Failed to load servers.json: ${it.message}")
            }
        }
    }

    private fun saveLocked() {
        runCatching {
            val mcpObj = JSONObject()
            for ((name, cfg) in servers) {
                mcpObj.put(name, JSONObject().apply {
                    put("enabled", cfg.enabled)
                    if (cfg.builtin) put("builtin", true)
                    if (cfg.note.isNotBlank()) put("note", cfg.note)
                    if (cfg.url.isNotBlank()) put("url", cfg.url)
                    if (cfg.headers.isNotEmpty()) {
                        put("headers", JSONObject().apply {
                            cfg.headers.forEach { (k, v) -> put(k, v) }
                        })
                    }
                    if (cfg.command.isNotBlank()) put("command", cfg.command)
                    if (cfg.args.isNotEmpty()) {
                        put("args", JSONArray().apply { cfg.args.forEach { put(it) } })
                    }
                    if (cfg.env.isNotEmpty()) {
                        put("env", JSONObject().apply {
                            cfg.env.forEach { (k, v) -> put(k, v) }
                        })
                    }
                    if (cfg.cachedTools.isNotEmpty()) {
                        put("cachedTools", JSONArray().apply { cfg.cachedTools.forEach { put(it) } })
                    }
                })
            }
            val root = JSONObject().put("mcpServers", mcpObj)
            serversFile.writeText(root.toString(2))
        }.onFailure {
            Log.w(TAG, "Failed to save servers.json: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "McpServerStore"
        const val BUILTIN_BROWSER_NAME = "browser"
        private const val DEFAULT_BROWSER_NOTE = "Built-in WebView Browser MCP Server"
    }
}
