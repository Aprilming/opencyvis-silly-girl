package ai.sillygirl.llm

import ai.sillygirl.config.ReasoningEffort
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * OkHttp-based client for Anthropic Messages API (/v1/messages).
 * Implements the same interface as LLMClient but with Anthropic protocol.
 */
class AnthropicClient(
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String,
    private val reasoningEffort: () -> ReasoningEffort = { ReasoningEffort.OFF },
) : LLMClientInterface, TextCompletionClient {

    @Volatile
    private var callObserver: ((LlmCallUsage) -> Unit)? = null

    override fun setCallObserver(observer: ((LlmCallUsage) -> Unit)?) {
        callObserver = observer
    }

    companion object {
        private const val TAG = "AnthropicClient"
        private const val MAX_RETRIES = 3
        private const val MAX_OUTPUT_TOKENS = 1024
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val READ_TIMEOUT_MS = 90_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private val httpClient = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun chatWithTools(messages: List<Map<String, Any>>): Map<String, Any?> =
        chatWithToolsBatch(messages).firstOrNull()
            ?: throw LLMException("Cannot parse Anthropic streaming response")

    override suspend fun chatWithToolsBatch(
        messages: List<Map<String, Any>>,
        mode: ToolSchema.Mode,
    ): List<Map<String, Any?>> =
        withContext(Dispatchers.IO) {
            var maxTokens = MAX_OUTPUT_TOKENS
            val callStartNs = System.nanoTime()
            var attempts = 0

            for (attempt in 0 until MAX_RETRIES) {
                attempts = attempt + 1
                val requestStartNs = System.nanoTime()
                try {
                    val effort = reasoningEffort()
                    // Anthropic requires max_tokens > thinking.budget_tokens.
                    val requiredMax = if (effort.isEnabled) {
                        effort.anthropicBudgetTokens + MAX_OUTPUT_TOKENS
                    } else {
                        MAX_OUTPUT_TOKENS
                    }
                    if (requiredMax > maxTokens) maxTokens = requiredMax

                    val payload = buildRequestPayload(messages, maxTokens, mode, effort)
                    val payloadStr = payload.toString()
                    Log.d(TAG, "Request to $baseUrl/v1/messages (attempt ${attempt + 1}), payload ${payloadStr.length} chars")

                    val request = Request.Builder()
                        .url("$baseUrl/v1/messages")
                        .post(payloadStr.toRequestBody(JSON_MEDIA_TYPE))
                        .addHeader("Authorization", "Bearer $apiKey")
                        .addHeader("Content-Type", "application/json")
                        .build()

                    val (code, errorBody, result) = httpClient.newCall(request).execute().use { response ->
                        val statusCode = response.code
                        if (statusCode !in 200..299) {
                            Triple(statusCode, response.body?.string()?.take(500) ?: "", null)
                        } else {
                            Triple(statusCode, "", parseSSEStream(response, requestStartNs))
                        }
                    }

                    if (code !in 200..299) {
                        if (code in 400..499 && code != 429) {
                            throw LLMException("Anthropic API error ($code): $errorBody")
                        }
                        if (attempt == MAX_RETRIES - 1) {
                            throw LLMException("Anthropic API failed after $MAX_RETRIES attempts: HTTP $code")
                        }
                        Log.w(TAG, "HTTP $code on attempt ${attempt + 1}, retrying...")
                        delay((1L shl attempt) * 1000)
                        continue
                    }

                    if (result != null && result.calls.isNotEmpty()) {
                        val totalMs = (System.nanoTime() - callStartNs) / 1_000_000
                        callObserver?.invoke(
                            LlmCallUsage(
                                promptTokens = result.promptTokens,
                                completionTokens = result.completionTokens,
                                reasoningTokens = result.reasoningTokens,
                                cachedTokens = result.cachedTokens,
                                outputChars = result.outputChars,
                                waitMs = result.waitMs,
                                thinkingMs = result.thinkingMs,
                                replyMs = result.replyMs,
                                toolArgsMs = result.toolArgsMs,
                                totalMs = totalMs,
                                attempts = attempts,
                            )
                        )
                        return@withContext result.calls
                    }

                    if (attempt < MAX_RETRIES - 1) {
                        Log.w(TAG, "Stream parse returned null, retrying with more tokens")
                        maxTokens *= 2
                        continue
                    }

                    throw LLMException("Cannot parse Anthropic streaming response")

                } catch (e: LLMException) {
                    throw e
                } catch (e: IOException) {
                    if (attempt == MAX_RETRIES - 1) {
                        throw LLMException("Anthropic API failed after $MAX_RETRIES attempts: ${e.message}")
                    }
                    Log.w(TAG, "Attempt ${attempt + 1} failed: ${e.message}")
                    delay((1L shl attempt) * 1000)
                } catch (e: Exception) {
                    throw LLMException("Anthropic API call failed: ${e.message}")
                }
            }
            throw LLMException("Anthropic API call failed: exhausted retries")
        }

    /**
     * Build the Anthropic /v1/messages request payload.
     *
     * Key differences from OpenAI:
     * - system prompt is a top-level "system" string, not a message
     * - tool definitions use input_schema (not parameters)
     * - tool_choice {"type":"any"} = must use a tool
     * - image content uses {type:"image", source:{type:"base64",...}}
     */
    private fun buildRequestPayload(
        messages: List<Map<String, Any>>,
        maxTokens: Int,
        mode: ToolSchema.Mode,
        effort: ReasoningEffort,
    ): JSONObject {
        var systemPrompt: String? = null
        val anthropicMessages = JSONArray()

        for (msg in messages) {
            val role = msg["role"] as? String ?: continue
            if (role == "system") {
                systemPrompt = msg["content"] as? String
                continue
            }

            val jsonMsg = JSONObject()
            jsonMsg.put("role", role)

            when (val content = msg["content"]) {
                is String -> jsonMsg.put("content", content)
                is List<*> -> {
                    val contentArray = JSONArray()
                    for (item in content) {
                        if (item is Map<*, *>) {
                            contentArray.put(convertContentBlock(item))
                        }
                    }
                    jsonMsg.put("content", contentArray)
                }
                else -> jsonMsg.put("content", content?.toString() ?: "")
            }
            anthropicMessages.put(jsonMsg)
        }

        return JSONObject().apply {
            put("model", model)
            if (systemPrompt != null) put("system", systemPrompt)
            put("messages", anthropicMessages)
            put("max_tokens", maxTokens)
            put("tools", ToolSchema.anthropicToolsArray(mode))
            if (effort.isEnabled) {
                put(
                    "thinking",
                    JSONObject().put("type", "enabled")
                        .put("budget_tokens", effort.anthropicBudgetTokens)
                )
                // Anthropic rejects forced tool use together with extended
                // thinking; rely on the system prompt to request a tool call.
                put("tool_choice", JSONObject().put("type", "auto"))
            } else {
                put("tool_choice", JSONObject().put("type", "any"))
            }
            put("stream", true)
        }
    }

    /**
     * Convert a content block from OpenAI format to Anthropic format.
     * Main conversion: image_url -> image with base64 source.
     */
    private fun convertContentBlock(block: Map<*, *>): JSONObject {
        val type = block["type"] as? String
        if (type == "image_url") {
            // Convert from {type:"image_url", image_url:{url:"data:image/jpeg;base64,..."}}
            // to {type:"image", source:{type:"base64", media_type:"image/jpeg", data:"..."}}
            val imageUrl = block["image_url"]
            val url = when (imageUrl) {
                is Map<*, *> -> imageUrl["url"] as? String ?: ""
                is String -> imageUrl
                else -> ""
            }
            val obj = JSONObject()
            obj.put("type", "image")
            val source = JSONObject()
            if (url.startsWith("data:")) {
                // Parse data URI: data:image/jpeg;base64,XXXX
                val commaIdx = url.indexOf(',')
                val meta = url.substring(5, url.indexOf(';')) // "image/jpeg"
                val data = url.substring(commaIdx + 1)
                source.put("type", "base64")
                source.put("media_type", meta)
                source.put("data", data)
            } else {
                // Plain URL - use url source type
                source.put("type", "url")
                source.put("url", url)
            }
            obj.put("source", source)
            return obj
        }

        // text and other types pass through
        val obj = JSONObject()
        for ((k, v) in block) {
            when (v) {
                is Map<*, *> -> {
                    val inner = JSONObject()
                    for ((ik, iv) in v) inner.put(ik.toString(), iv)
                    obj.put(k.toString(), inner)
                }
                else -> obj.put(k.toString(), v)
            }
        }
        return obj
    }

    /**
     * Parse Anthropic SSE stream.
     *
     * Anthropic event types:
     * - message_start: {message: {id, model, ...}}
     * - content_block_start: {index, content_block: {type: "tool_use", id, name}}
     * - content_block_delta: {index, delta: {type: "input_json_delta", partial_json: "..."}}
     * - content_block_stop: {index}
     * - message_delta: {delta: {stop_reason: "tool_use"}, usage: {...}}
     * - message_stop
     *
     * [T-sub-agents] A response may contain several tool_use blocks; each one
     * is accumulated under its content-block index and returned together.
     */
    private class StreamOutcome(
        val calls: List<Map<String, Any?>>,
        val promptTokens: Int? = null,
        val completionTokens: Int? = null,
        val reasoningTokens: Int? = null,
        val cachedTokens: Int? = null,
        val outputChars: Int = 0,
        val waitMs: Long = 0,
        val thinkingMs: Long = 0,
        val replyMs: Long = 0,
        val toolArgsMs: Long = 0,
    )

    private fun parseSSEStream(
        response: okhttp3.Response,
        requestStartNs: Long,
    ): StreamOutcome {
        val body = response.body ?: return StreamOutcome(emptyList())
        val reader = BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))

        val toolBlocks = sortedMapOf<Int, StringBuilder>()
        val textBuilder = StringBuilder()
        var stopReason: String? = null

        var inputTokens: Int? = null
        var outputTokens: Int? = null
        var cacheReadTokens: Int? = null
        var cacheWriteTokens: Int? = null
        var outputChars = 0
        var firstEventAt = -1L
        var firstReasoningAt = -1L
        var sawReasoning = false
        var firstToolArgAt = -1L
        var firstTextAt = -1L

        fun elapsedMs(): Long =
            (System.nanoTime() - requestStartNs) / 1_000_000

        fun outcome(calls: List<Map<String, Any?>>): StreamOutcome {
            val end = elapsedMs()
            val firstVisible = when {
                firstToolArgAt >= 0 && firstTextAt >= 0 -> minOf(firstToolArgAt, firstTextAt)
                firstToolArgAt >= 0 -> firstToolArgAt
                firstTextAt >= 0 -> firstTextAt
                else -> -1L
            }
            val thinking = if (sawReasoning && firstReasoningAt >= 0) {
                ((if (firstVisible >= 0) firstVisible else end) - firstReasoningAt)
                    .coerceAtLeast(0L)
            } else 0L
            val toolArgs = if (firstToolArgAt >= 0) {
                (end - firstToolArgAt).coerceAtLeast(0L)
            } else 0L
            val reply = if (toolArgs == 0L && firstTextAt >= 0) {
                (end - firstTextAt).coerceAtLeast(0L)
            } else 0L

            // Anthropic reports non-cached input in input_tokens and cache
            // traffic separately; together they are the full prompt.
            val prompt = listOfNotNull(inputTokens, cacheReadTokens, cacheWriteTokens)
                .takeIf { it.isNotEmpty() }?.sum()

            return StreamOutcome(
                calls = calls,
                promptTokens = prompt,
                completionTokens = outputTokens,
                reasoningTokens = null,
                cachedTokens = cacheReadTokens,
                outputChars = outputChars,
                waitMs = (if (firstEventAt >= 0) firstEventAt else end).coerceAtLeast(0L),
                thinkingMs = thinking,
                replyMs = reply,
                toolArgsMs = toolArgs,
            )
        }

        fun readUsage(usage: JSONObject?) {
            if (usage == null) return
            if (usage.has("input_tokens")) inputTokens = usage.optInt("input_tokens")
            if (usage.has("output_tokens")) outputTokens = usage.optInt("output_tokens")
            if (usage.has("cache_read_input_tokens")) {
                cacheReadTokens = usage.optInt("cache_read_input_tokens")
            }
            if (usage.has("cache_creation_input_tokens")) {
                cacheWriteTokens = usage.optInt("cache_creation_input_tokens")
            }
        }

        try {
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val currentLine = line ?: continue

                if (!currentLine.startsWith("data:")) continue
                val data = currentLine.removePrefix("data:").trim()
                if (data.isEmpty()) continue

                val event: JSONObject = try {
                    JSONObject(data)
                } catch (e: Exception) {
                    Log.d(TAG, "Skipping non-JSON SSE line: ${data.take(100)}")
                    continue
                }
                if (firstEventAt < 0) firstEventAt = elapsedMs()

                val eventType = event.optString("type", "")
                val blockIndex = event.optInt("index", 0)

                when (eventType) {
                    "message_start" -> {
                        readUsage(event.optJSONObject("message")?.optJSONObject("usage"))
                    }
                    "content_block_start" -> {
                        val block = event.optJSONObject("content_block")
                        when (block?.optString("type", "")) {
                            "tool_use" -> toolBlocks.getOrPut(blockIndex) { StringBuilder() }
                            "thinking" -> {
                                if (!sawReasoning) {
                                    sawReasoning = true
                                    firstReasoningAt = elapsedMs()
                                }
                            }
                        }
                    }
                    "content_block_delta" -> {
                        val delta = event.optJSONObject("delta") ?: continue
                        when (delta.optString("type", "")) {
                            "input_json_delta" -> {
                                val chunk = delta.optString("partial_json", "")
                                if (chunk.isNotEmpty()) {
                                    if (firstToolArgAt < 0) firstToolArgAt = elapsedMs()
                                    outputChars += chunk.length
                                    toolBlocks.getOrPut(blockIndex) { StringBuilder() }.append(chunk)
                                }
                            }
                            "text_delta" -> {
                                val text = delta.optString("text", "")
                                if (text.isNotEmpty()) {
                                    if (firstTextAt < 0) firstTextAt = elapsedMs()
                                    outputChars += text.length
                                    textBuilder.append(text)
                                }
                            }
                            "thinking_delta" -> {
                                if (!sawReasoning) {
                                    sawReasoning = true
                                    firstReasoningAt = elapsedMs()
                                }
                            }
                        }
                    }
                    "message_delta" -> {
                        val delta = event.optJSONObject("delta")
                        val sr = delta?.optString("stop_reason", "")
                        if (!sr.isNullOrEmpty()) stopReason = sr
                        readUsage(event.optJSONObject("usage"))
                    }
                    "message_stop" -> break
                }
            }
        } finally {
            reader.close()
            body.close()
        }

        if (toolBlocks.isNotEmpty()) {
            val parsed = toolBlocks.values.mapNotNull { parseFunctionCallArgs(it.toString()) }
            if (parsed.isNotEmpty()) {
                Log.d(TAG, "Using ${parsed.size} tool_use block(s)")
                return outcome(parsed)
            }
        }

        // Fallback: text content
        if (textBuilder.isNotEmpty()) {
            Log.w(TAG, "No tool_use in stream, trying text fallback: ${textBuilder.take(300)}")
            return outcome(
                listOfNotNull(ResponseParser.extractJsonFromText(textBuilder.toString()))
            )
        }

        Log.w(TAG, "Stream ended without parseable result")
        return outcome(emptyList())
    }

    private fun parseFunctionCallArgs(argsStr: String): Map<String, Any?>? {
        return try {
            ResponseParser.jsonObjectToMap(JSONObject(argsStr))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse tool args: ${argsStr.take(200)}", e)
            null
        }
    }

    /**
     * Plain text completion without tools, used for context summarization.
     * Non-streaming for the same reason as the OpenAI-compatible client.
     */
    override suspend fun completeText(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
    ): String = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("model", model)
            put("system", systemPrompt)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "user").put("content", userPrompt))
            })
            put("max_tokens", maxTokens)
            put("stream", false)
        }
        var lastError = "unknown error"

        for (attempt in 0 until MAX_RETRIES) {
            try {
                val request = Request.Builder()
                    .url("$baseUrl/v1/messages")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .addHeader("Authorization", "Bearer $apiKey")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = httpClient.newCall(request).execute()
                val code = response.code
                val bodyStr = response.body?.string() ?: ""
                response.close()

                if (code !in 200..299) {
                    lastError = "HTTP $code: ${bodyStr.take(500)}"
                    if (code in 400..499 && code != 429) {
                        throw LLMException("Anthropic summary error ($code): ${bodyStr.take(500)}")
                    }
                    if (attempt < MAX_RETRIES - 1) delay((1L shl attempt) * 1000)
                    continue
                }

                val blocks = JSONObject(bodyStr).optJSONArray("content")
                val text = buildString {
                    if (blocks != null) {
                        for (i in 0 until blocks.length()) {
                            val block = blocks.optJSONObject(i) ?: continue
                            if (block.optString("type") == "text") {
                                append(block.optString("text", ""))
                            }
                        }
                    }
                }
                if (text.isNotBlank()) return@withContext text.trim()

                lastError = "empty completion content"
                if (attempt < MAX_RETRIES - 1) delay((1L shl attempt) * 1000)
            } catch (e: LLMException) {
                throw e
            } catch (e: IOException) {
                lastError = e.message ?: "I/O error"
                if (attempt < MAX_RETRIES - 1) delay((1L shl attempt) * 1000)
            } catch (e: Exception) {
                throw LLMException("Anthropic summary call failed: ${e.message}")
            }
        }
        throw LLMException("Anthropic summary failed: $lastError")
    }

    override fun shutdown() {
        try {
            httpClient.dispatcher.executorService.shutdown()
            httpClient.connectionPool.evictAll()
        } catch (_: Exception) {}
    }
}
