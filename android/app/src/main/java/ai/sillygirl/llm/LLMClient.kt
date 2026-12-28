package ai.sillygirl.llm

import ai.sillygirl.config.ConfigRepository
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
 * OkHttp-based client for OpenAI-compatible /chat/completions endpoint.
 * Uses connection pooling, HTTP/2, and streaming (SSE) for lower latency.
 */
class LLMClient(
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String,
    private val temperature: Double = DEFAULT_TEMPERATURE,
    private val provider: String = ConfigRepository.PROVIDER_OPENAI,
    /**
     * Read for every request so a temporary per-conversation override can
     * change mid-run without rebuilding the engine.
     */
    private val reasoningEffort: () -> ReasoningEffort = { ReasoningEffort.OFF },
) : LLMClientInterface, TextCompletionClient {

    @Volatile
    private var callObserver: ((LlmCallUsage) -> Unit)? = null

    override fun setCallObserver(observer: ((LlmCallUsage) -> Unit)?) {
        callObserver = observer
    }

    companion object {
        private const val TAG = "LLMClient"
        private const val MAX_RETRIES = 6
        private const val MAX_OUTPUT_TOKENS = 1024
        private const val DEFAULT_TEMPERATURE = 0.1
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val READ_TIMEOUT_MS = 90_000L  // longer for streaming
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private val httpClient = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)  // we handle retries ourselves
        .build()

    /**
     * SiliconFlow rejects `tool_choice: "required"` (error 20015) but accepts
     * "auto"; its vision models still emit tool calls when the prompt asks for
     * them, so "auto" is the compatible choice for that endpoint.
     */
    private val toolChoice: String =
        if (baseUrl.contains("siliconflow", ignoreCase = true)) "auto" else "required"

    /**
     * Send messages to the OpenAI-compatible /chat/completions endpoint with tool calling.
     * Uses streaming (SSE) to parse the function_call as soon as it arrives.
     * Falls back to non-streaming on stream parse failure.
     *
     * @param messages List of message maps in OpenAI format
     * @return Map of action parameters from the tool call
     * @throws LLMException if all retries fail
     */
    override suspend fun chatWithTools(messages: List<Map<String, Any>>): Map<String, Any?> =
        chatWithToolsBatch(messages).firstOrNull()
            ?: throw LLMException("Cannot parse LLM streaming response")

    /**
     * Send messages to the OpenAI-compatible /chat/completions endpoint with tool calling.
     * Uses streaming (SSE) to parse the function_call as soon as it arrives.
     * Falls back to non-streaming on stream parse failure.
     *
     * @param messages List of message maps in OpenAI format
     * @return Every action parameter map the model returned this turn
     * @throws LLMException if all retries fail
     */
    override suspend fun chatWithToolsBatch(
        messages: List<Map<String, Any>>,
        mode: ToolSchema.Mode,
    ): List<Map<String, Any?>> =
        withContext(Dispatchers.IO) {
            val messagesArray = convertMessagesToJson(messages)
            var maxTokens = MAX_OUTPUT_TOKENS
            val callStartNs = System.nanoTime()
            // Some OpenAI-compatible gateways reject stream_options. Start by
            // asking for usage (needed for exact token accounting) and fall
            // back to a plain stream if the endpoint pushes back.
            var includeUsage = true
            // One-shot compatibility fallback for endpoints that reject the
            // requested reasoning/thinking parameters with HTTP 400.
            var reasoningOverride: String? = null
            var disableReasoningParam = false
            var reasoningFallbackUsed = false
            var attempts = 0

            for (attempt in 0 until MAX_RETRIES) {
                attempts = attempt + 1
                val requestStartNs = System.nanoTime()
                try {
                    val effort = reasoningEffort()
                    if (effort.outputTokenBudget > maxTokens) {
                        maxTokens = effort.outputTokenBudget
                    }
                    val payload = JSONObject().apply {
                        put("model", model)
                        put("messages", messagesArray)
                        put("max_tokens", maxTokens)
                        put("temperature", temperature)
                        put("tools", ToolSchema.toolsArray(mode))
                        put("tool_choice", toolChoice)
                        applyReasoningParams(
                            this,
                            effort,
                            reasoningOverride = reasoningOverride,
                            disableReasoningParam = disableReasoningParam,
                        )
                        put("stream", true)
                        if (includeUsage) {
                            put(
                                "stream_options",
                                JSONObject().put("include_usage", true)
                            )
                        }
                    }

                    val payloadStr = payload.toString()
                    Log.d(TAG, "Request to $baseUrl/chat/completions (attempt ${attempt + 1}), payload ${payloadStr.length} chars, stream=true")

                    val request = Request.Builder()
                        .url("$baseUrl/chat/completions")
                        .post(payloadStr.toRequestBody(JSON_MEDIA_TYPE))
                        .addHeader("Authorization", "Bearer $apiKey")
                        .build()

                    val response = httpClient.newCall(request).execute()
                    val code = response.code

                    if (code !in 200..299) {
                        val errorBody = response.body?.string()?.take(500) ?: ""
                        response.close()

                        // Graceful degradation for gateways that do not know
                        // stream_options: retry without asking for usage.
                        if (includeUsage && code == 400 &&
                            (errorBody.contains("stream_options", ignoreCase = true) ||
                                errorBody.contains("include_usage", ignoreCase = true))
                        ) {
                            Log.w(TAG, "Endpoint rejected stream_options; retrying without usage")
                            includeUsage = false
                            continue
                        }

                        // GLM always-thinking models reject turning thinking
                        // off and only accept low/high/max. Retry once with
                        // `reasoning_effort: "low"` instead of failing the run.
                        if (code == 400 && !reasoningFallbackUsed) {
                            val lowerError = errorBody.lowercase()
                            val wantsLow = errorBody.contains("不支持关闭思考") ||
                                errorBody.contains("请使用 low") ||
                                (errorBody.contains("1210") &&
                                    (errorBody.contains("思考") ||
                                        lowerError.contains("reasoning") ||
                                        lowerError.contains("thinking")))
                            if (wantsLow) {
                                Log.w(
                                    TAG,
                                    "Endpoint rejected thinking-off setting; retrying with reasoning_effort=low"
                                )
                                reasoningOverride = "low"
                                disableReasoningParam = false
                                reasoningFallbackUsed = true
                                continue
                            }
                            val rejectsReasoningParam =
                                errorBody.contains("reasoning_effort") ||
                                    errorBody.contains("enable_thinking") ||
                                    errorBody.contains("thinking_budget") ||
                                    (lowerError.contains("thinking") &&
                                        (lowerError.contains("invalid") ||
                                            lowerError.contains("unsupported") ||
                                            lowerError.contains("unknown") ||
                                            errorBody.contains("不支持")))
                            if (rejectsReasoningParam) {
                                Log.w(
                                    TAG,
                                    "Endpoint rejected reasoning parameters; retrying without them"
                                )
                                reasoningOverride = null
                                disableReasoningParam = true
                                reasoningFallbackUsed = true
                                continue
                            }
                        }

                        if (code in 400..499 && code != 429) {
                            throw LLMException("LLM API error ($code): $errorBody")
                        }
                        if (attempt == MAX_RETRIES - 1) {
                            throw LLMException("LLM API failed after $MAX_RETRIES attempts: HTTP $code")
                        }
                        Log.w(TAG, "HTTP $code on attempt ${attempt + 1}, retrying...")
                        delay((1L shl attempt) * 1000)
                        continue
                    }

                    // Parse SSE stream
                    val outcome = parseSSEStream(response, requestStartNs)
                    if (outcome.calls.isNotEmpty()) {
                        val totalMs = (System.nanoTime() - callStartNs) / 1_000_000
                        callObserver?.invoke(
                            LlmCallUsage(
                                promptTokens = outcome.promptTokens,
                                completionTokens = outcome.completionTokens,
                                reasoningTokens = outcome.reasoningTokens,
                                cachedTokens = outcome.cachedTokens,
                                outputChars = outcome.outputChars,
                                waitMs = outcome.waitMs,
                                thinkingMs = outcome.thinkingMs,
                                replyMs = outcome.replyMs,
                                toolArgsMs = outcome.toolArgsMs,
                                totalMs = totalMs,
                                attempts = attempts,
                            )
                        )
                        return@withContext outcome.calls
                    }

                    // If streaming parse returned empty, check for incomplete
                    response.close()
                    if (attempt < MAX_RETRIES - 1) {
                        Log.w(TAG, "Stream parse returned null, retrying with more tokens")
                        maxTokens *= 2
                        continue
                    }

                    throw LLMException("Cannot parse LLM streaming response")

                } catch (e: LLMException) {
                    throw e
                } catch (e: IOException) {
                    if (attempt == MAX_RETRIES - 1) {
                        throw LLMException(
                            "LLM API failed after $MAX_RETRIES attempts: ${e.message}"
                        )
                    }
                    Log.w(TAG, "Attempt ${attempt + 1} failed: ${e.message}")
                    delay((1L shl attempt) * 1000)
                } catch (e: Exception) {
                    throw LLMException("LLM API call failed: ${e.message}")
                }
            }

            throw LLMException("LLM API call failed: exhausted retries")
        }

    private class ToolCallAccumulator {
        var name: String = ""
        val arguments = StringBuilder()
    }

    /**
     * Add the provider's native reasoning switch to an agent request.
     *
     * OpenAI-compatible endpoints use `reasoning_effort`; Kimi only exposes an
     * enabled/disabled thinking block; Qwen uses `enable_thinking` plus an
     * optional token budget. OFF deliberately sends nothing for generic
     * providers, preserving the behaviour of models that reason by default.
     */
    private fun applyReasoningParams(
        payload: JSONObject,
        effort: ReasoningEffort,
        reasoningOverride: String? = null,
        disableReasoningParam: Boolean = false,
    ) {
        if (disableReasoningParam) return
        if (reasoningOverride != null) {
            payload.put("reasoning_effort", reasoningOverride)
            return
        }
        when {
            isGlmReasoningProvider -> {
                if (effort.isEnabled) {
                    // GLM only accepts low / high / max; collapse MEDIUM to high.
                    val mapped = when (effort) {
                        ReasoningEffort.LOW -> "low"
                        ReasoningEffort.MEDIUM, ReasoningEffort.HIGH -> "high"
                        ReasoningEffort.OFF -> null
                    }
                    if (mapped != null) payload.put("reasoning_effort", mapped)
                }
            }
            provider == ConfigRepository.PROVIDER_KIMI -> {
                payload.put(
                    "thinking",
                    JSONObject().put("type", if (effort.isEnabled) "enabled" else "disabled"),
                )
            }
            isQwenReasoningModel -> {
                payload.put("enable_thinking", effort.isEnabled)
                if (effort.isEnabled) {
                    payload.put("thinking_budget", effort.anthropicBudgetTokens)
                }
            }
            effort.isEnabled -> payload.put("reasoning_effort", effort.storageValue)
        }
    }

    private val isGlmReasoningProvider: Boolean
        get() = provider == ConfigRepository.PROVIDER_GLM ||
            model.lowercase().startsWith("glm")

    /**
     * Background summaries/memory extraction should never spend tokens on
     * hidden reasoning. Kimi and Qwen otherwise default to thinking on, so
     * explicitly disable it for them; other providers need no switch.
     */
    private fun applySummaryReasoningParams(payload: JSONObject) {
        when {
            provider == ConfigRepository.PROVIDER_KIMI -> {
                payload.put("thinking", JSONObject().put("type", "disabled"))
            }
            isQwenReasoningModel -> payload.put("enable_thinking", false)
        }
    }

    private val isQwenReasoningModel: Boolean
        get() = model.contains("qwen3") || model.contains("qwq")

    /**
     * Parse SSE stream from the OpenAI-compatible /chat/completions API.
     *
     * Each chunk: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"..."}}]}, "finish_reason":null}]}
     * Final chunk: {"choices":[{"delta":{}, "finish_reason":"tool_calls"}]}
     *
     * [T-sub-agents] Tool calls are accumulated by `index`, because a model
     * with parallel tool calling streams several calls in one response.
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

        val toolCalls = sortedMapOf<Int, ToolCallAccumulator>()
        val contentBuilder = StringBuilder()
        var finishReason: String? = null

        var usage: JSONObject? = null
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
            val wait = if (firstEventAt >= 0) firstEventAt else end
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

            val details = usage?.optJSONObject("completion_tokens_details")
            val promptDetails = usage?.optJSONObject("prompt_tokens_details")
            return StreamOutcome(
                calls = calls,
                promptTokens = usage?.takeIf { it.has("prompt_tokens") }?.optInt("prompt_tokens"),
                completionTokens = usage?.takeIf { it.has("completion_tokens") }
                    ?.optInt("completion_tokens"),
                reasoningTokens = details?.optInt("reasoning_tokens"),
                cachedTokens = promptDetails?.optInt("cached_tokens"),
                outputChars = outputChars,
                waitMs = wait.coerceAtLeast(0L),
                thinkingMs = thinking,
                replyMs = reply,
                toolArgsMs = toolArgs,
            )
        }

        try {
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val currentLine = line ?: continue

                if (!currentLine.startsWith("data:")) continue
                val data = currentLine.removePrefix("data:").trim()
                if (data == "[DONE]") break
                if (data.isEmpty()) continue

                val event: JSONObject = try {
                    JSONObject(data)
                } catch (e: Exception) {
                    Log.d(TAG, "Skipping non-JSON SSE line: ${data.take(100)}")
                    continue
                }
                if (firstEventAt < 0) firstEventAt = elapsedMs()

                // Usage can arrive on its own final chunk (empty choices) or
                // alongside a normal delta. Keep the latest complete block.
                event.optJSONObject("usage")?.let { usage = it }
                event.optJSONObject("response")?.optJSONObject("usage")?.let { usage = it }

                val eventType = event.optString("type", "")
                if (eventType == "response.function_call_arguments.done") {
                    val args = event.optString("arguments", "")
                    if (args.isNotEmpty()) {
                        Log.d(TAG, "Got Responses-style function_call args (${args.length} chars)")
                        outputChars += args.length
                        parseFunctionCallArgs(args)?.let { return outcome(listOf(it)) }
                    }
                }

                if (eventType == "response.output_text.done") {
                    val text = event.optString("text", "")
                    if (text.isNotEmpty()) {
                        outputChars += text.length
                        ResponseParser.extractJsonFromText(text)?.let {
                            return outcome(listOf(it))
                        }
                    }
                }

                val choices = event.optJSONArray("choices") ?: continue
                if (choices.length() == 0) continue
                val choice = choices.getJSONObject(0)

                // Capture finish_reason when present
                val fr = choice.optString("finish_reason", "")
                if (fr.isNotEmpty() && fr != "null") {
                    finishReason = fr
                }

                val delta = choice.optJSONObject("delta") ?: continue

                // Reasoning deltas carry no visible answer; remember when they
                // start so the UI can separate thinking from the reply.
                val reasoning = delta.optString("reasoning_content", "")
                    .ifEmpty { delta.optString("reasoning", "") }
                if (reasoning.isNotEmpty() && reasoning != "null") {
                    if (!sawReasoning) {
                        sawReasoning = true
                        firstReasoningAt = elapsedMs()
                    }
                }

                // Accumulate every tool_call by its index.
                val deltaToolCalls = delta.optJSONArray("tool_calls")
                if (deltaToolCalls != null && deltaToolCalls.length() > 0) {
                    for (i in 0 until deltaToolCalls.length()) {
                        val call = deltaToolCalls.optJSONObject(i) ?: continue
                        val index = if (call.has("index")) call.optInt("index", i) else i
                        val accumulator = toolCalls.getOrPut(index) { ToolCallAccumulator() }
                        val function = call.optJSONObject("function")
                        val name = function?.optString("name", "") ?: ""
                        if (name.isNotEmpty()) accumulator.name = name
                        val argChunk = function?.optString("arguments", "") ?: ""
                        if (argChunk.isNotEmpty()) {
                            if (firstToolArgAt < 0) firstToolArgAt = elapsedMs()
                            outputChars += argChunk.length
                            accumulator.arguments.append(argChunk)
                        }
                    }
                }

                // Accumulate text content (fallback if model ignores tool_choice)
                // Note: optString returns "null" for JSON null values on Android
                val content = delta.optString("content", "")
                if (content.isNotEmpty() && content != "null") {
                    if (firstTextAt < 0) firstTextAt = elapsedMs()
                    outputChars += content.length
                    contentBuilder.append(content)
                }
            }
        } finally {
            reader.close()
            body.close()
        }

        // Finish_reason arrived before we checked (args already accumulated)
        if (toolCalls.isNotEmpty()) {
            val parsed = parseToolCalls(toolCalls)
            if (parsed.isNotEmpty()) {
                Log.d(TAG, "Using ${parsed.size} accumulated tool_call(s)")
                return outcome(parsed)
            }
        }

        // Fallback: model returned plain text instead of tool_call
        if (contentBuilder.isNotEmpty()) {
            Log.w(TAG, "No tool_call in stream, trying text fallback: ${contentBuilder.take(300)}")
            return outcome(
                listOfNotNull(ResponseParser.extractJsonFromText(contentBuilder.toString()))
            )
        }

        Log.w(TAG, "Stream ended without parseable result")
        return outcome(emptyList())
    }

    private fun parseToolCalls(
        accumulators: Map<Int, ToolCallAccumulator>,
    ): List<Map<String, Any?>> = accumulators.values.mapNotNull { accumulator ->
        parseFunctionCallArgs(accumulator.arguments.toString())
    }

    /**
     * Parse function_call arguments JSON string into a Map.
     * Falls back to regex-based field extraction when SSE streaming corrupts
     * escaped quotes (e.g. \"iphone16pro\" decoded to bare "iphone16pro").
     */
    private fun parseFunctionCallArgs(argsStr: String): Map<String, Any?>? {
        Log.d(TAG, "parseFunctionCallArgs raw: ${argsStr.take(500)}")
        // 1. Try direct JSON parse
        try {
            return ResponseParser.jsonObjectToMap(JSONObject(argsStr))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse function_call arguments: ${argsStr.take(200)}", e)
        }

        // 2. Try closing truncated JSON (missing trailing "}")
        if (!argsStr.trimEnd().endsWith("}")) {
            try {
                return ResponseParser.jsonObjectToMap(JSONObject("$argsStr}"))
            } catch (_: Exception) {}
        }

        // 3. Regex-based field extraction for malformed JSON
        //    (handles SSE decoding corrupting escaped quotes in string values)
        return ResponseParser.extractFieldsFromMalformedJson(argsStr)
    }

    /**
     * Convert messages list to JSONArray in OpenAI chat/completions format.
     * Handles nested Maps (e.g. image_url: {url: "..."}).
     */
    private fun convertMessagesToJson(messages: List<Map<String, Any>>): JSONArray {
        val array = JSONArray()
        for (msg in messages) {
            val jsonMsg = JSONObject()
            jsonMsg.put("role", msg["role"])

            when (val content = msg["content"]) {
                is String -> jsonMsg.put("content", content)
                is List<*> -> {
                    val contentArray = JSONArray()
                    for (item in content) {
                        if (item is Map<*, *>) {
                            contentArray.put(mapToJsonObject(item))
                        }
                    }
                    jsonMsg.put("content", contentArray)
                }
                else -> jsonMsg.put("content", content?.toString() ?: "")
            }

            array.put(jsonMsg)
        }
        return array
    }

    /** Recursively convert a Map to JSONObject, handling nested Maps. */
    private fun mapToJsonObject(map: Map<*, *>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in map) {
            when (v) {
                is Map<*, *> -> obj.put(k.toString(), mapToJsonObject(v))
                else -> obj.put(k.toString(), v)
            }
        }
        return obj
    }

    /**
     * Plain text completion without tools, used for context summarization.
     * Non-streaming: summaries are short and the caller is already on an IO
     * dispatcher, so SSE parsing would add complexity for no benefit.
     */
    override suspend fun completeText(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
    ): String = withContext(Dispatchers.IO) {
        val messagesArray = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            put(JSONObject().put("role", "user").put("content", userPrompt))
        }
        var lastError: String = "unknown error"

        for (attempt in 0 until MAX_RETRIES) {
            try {
                val payload = JSONObject().apply {
                    put("model", model)
                    put("messages", messagesArray)
                    put("max_tokens", maxTokens)
                    put("temperature", temperature)
                    put("stream", false)
                    applySummaryReasoningParams(this)
                }

                val request = Request.Builder()
                    .url("$baseUrl/chat/completions")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .addHeader("Authorization", "Bearer $apiKey")
                    .build()

                val response = httpClient.newCall(request).execute()
                val code = response.code
                val bodyStr = response.body?.string() ?: ""
                response.close()

                if (code !in 200..299) {
                    lastError = "HTTP $code: ${bodyStr.take(500)}"
                    if (code in 400..499 && code != 429) {
                        throw LLMException("LLM summary error ($code): ${bodyStr.take(500)}")
                    }
                    if (attempt < MAX_RETRIES - 1) delay((1L shl attempt) * 1000)
                    continue
                }

                val content = JSONObject(bodyStr)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                if (content.isNotBlank()) return@withContext content.trim()

                lastError = "empty completion content"
                if (attempt < MAX_RETRIES - 1) delay((1L shl attempt) * 1000)
            } catch (e: LLMException) {
                throw e
            } catch (e: IOException) {
                lastError = e.message ?: "I/O error"
                if (attempt < MAX_RETRIES - 1) delay((1L shl attempt) * 1000)
            } catch (e: Exception) {
                throw LLMException("LLM summary call failed: ${e.message}")
            }
        }
        throw LLMException("LLM summary failed: $lastError")
    }

    /**
     * Shut down the HTTP client and release connections.
     */
    override fun shutdown() {
        try {
            httpClient.dispatcher.executorService.shutdown()
            httpClient.connectionPool.evictAll()
        } catch (_: Exception) {
            // Ignore — may already be shut down
        }
    }
}

/**
 * Exception type for LLM client errors.
 *
 * [isContextOverflow] marks provider rejections caused by a prompt that no
 * longer fits the model's context window. The agent loop can recover from
 * those by compacting history and retrying, unlike auth or parameter errors.
 */
class LLMException(
    message: String,
    cause: Throwable? = null,
    val isContextOverflow: Boolean = looksLikeContextOverflow(message),
) : Exception(message, cause) {

    companion object {
        /**
         * Provider-specific phrases for "the input does not fit the context
         * window". Kept deliberately narrow so ordinary 400s (bad API key,
         * unsupported parameter) stay fatal instead of causing a pointless
         * compaction loop.
         */
        private val CONTEXT_OVERFLOW_HINTS = listOf(
            "context_length_exceeded",
            "maximum context length",
            "context length",
            "context window",
            "prompt is too long",
            "input is too long",
            "input length",
            "too many tokens",
            "token limit",
            "reduce the length",
            "exceeds the model's maximum",
            "超出",
            "过长",
        )

        fun looksLikeContextOverflow(message: String?): Boolean {
            val text = message?.lowercase() ?: return false
            return CONTEXT_OVERFLOW_HINTS.any { it in text }
        }
    }
}
