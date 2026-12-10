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
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * OkHttp-based client for Ollama native /api/chat endpoint.
 * Uses non-streaming (stream:false) since local inference has no network latency benefit.
 *
 * Key protocol differences from OpenAI-compatible:
 * - Endpoint: /api/chat (not /chat/completions)
 * - Images: message.images = [base64] (not image_url content blocks)
 * - tool_calls[].function.arguments is an object (not a JSON string)
 * - No Authorization header needed
 * - System prompt: separate message with role=system (same as OpenAI)
 */
class OllamaClient(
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
        private const val TAG = "OllamaClient"
        private const val MAX_RETRIES = 6
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val READ_TIMEOUT_MS = 300_000L  // 5 min — local inference is slow
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private val httpClient = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun chatWithTools(messages: List<Map<String, Any>>): Map<String, Any?> =
        chatWithToolsBatch(messages).firstOrNull()
            ?: throw LLMException("Cannot parse Ollama response")

    override suspend fun chatWithToolsBatch(
        messages: List<Map<String, Any>>,
        mode: ToolSchema.Mode,
    ): List<Map<String, Any?>> =
        withContext(Dispatchers.IO) {
            val callStartNs = System.nanoTime()
            for (attempt in 0 until MAX_RETRIES) {
                try {
                    val payload = buildPayload(messages, mode, reasoningEffort())
                    val payloadStr = payload.toString()
                    Log.d(TAG, "Request to $baseUrl/api/chat (attempt ${attempt + 1}), payload ${payloadStr.length} chars")

                    val request = Request.Builder()
                        .url("$baseUrl/api/chat")
                        .post(payloadStr.toRequestBody(JSON_MEDIA_TYPE))
                        .build()

                    val (code, bodyStr) = httpClient.newCall(request).execute().use { response ->
                        val statusCode = response.code
                        val text = if (statusCode !in 200..299) {
                            response.body?.string()?.take(500) ?: ""
                        } else {
                            response.body?.string() ?: ""
                        }
                        statusCode to text
                    }

                    if (code !in 200..299) {
                        if (code in 400..499) {
                            throw LLMException("Ollama API error ($code): $bodyStr")
                        }
                        if (attempt == MAX_RETRIES - 1) {
                            throw LLMException("Ollama API failed after $MAX_RETRIES attempts: HTTP $code")
                        }
                        Log.w(TAG, "HTTP $code on attempt ${attempt + 1}, retrying...")
                        delay((1L shl attempt) * 1000)
                        continue
                    }

                    if (bodyStr.isEmpty()) {
                        if (attempt < MAX_RETRIES - 1) {
                            Log.w(TAG, "Empty response, retrying...")
                            continue
                        }
                        throw LLMException("Ollama returned empty response")
                    }

                    val result = parseResponse(bodyStr)
                    if (!result.isNullOrEmpty()) {
                        notifyObserver(bodyStr, result, callStartNs)
                        return@withContext result
                    }

                    if (attempt < MAX_RETRIES - 1) {
                        Log.w(TAG, "Failed to parse response, retrying (attempt ${attempt + 1})...")
                        delay((1L shl attempt) * 1000)
                        continue
                    }
                    throw LLMException("Cannot parse Ollama response after $MAX_RETRIES attempts")

                } catch (e: LLMException) {
                    throw e
                } catch (e: IOException) {
                    if (attempt == MAX_RETRIES - 1) {
                        val hint = if (e.message?.contains("Connect") == true || e.message?.contains("refused") == true) {
                            " — is Ollama running? Check with: ollama ps"
                        } else ""
                        throw LLMException("Ollama connection failed after $MAX_RETRIES attempts: ${e.message}$hint")
                    }
                    Log.w(TAG, "Attempt ${attempt + 1} failed: ${e.message}")
                    delay((1L shl attempt) * 1000)
                } catch (e: Exception) {
                    throw LLMException("Ollama API call failed: ${e.message}")
                }
            }
            throw LLMException("Ollama API call failed: exhausted retries")
        }

    /**
     * Build the Ollama /api/chat request payload.
     *
     * Converts from the app's OpenAI-format messages:
     * - system message: passed as-is (role=system)
     * - user message with [image_url, text] content: extract base64 into message.images
     * - assistant message: passed as-is (plain text content)
     */
    private fun buildPayload(
        messages: List<Map<String, Any>>,
        mode: ToolSchema.Mode = ToolSchema.Mode.MAIN,
        effort: ReasoningEffort = ReasoningEffort.OFF,
    ): JSONObject {
        val ollamaMessages = JSONArray()

        for (msg in messages) {
            val role = msg["role"] as? String ?: continue
            val ollamaMsg = JSONObject().put("role", role)

            when (val content = msg["content"]) {
                is String -> ollamaMsg.put("content", content)
                is List<*> -> {
                    // Multimodal content: extract text and images separately
                    val textParts = mutableListOf<String>()
                    val images = JSONArray()

                    for (item in content) {
                        if (item !is Map<*, *>) continue
                        when (item["type"]) {
                            "text" -> {
                                val text = item["text"] as? String
                                if (!text.isNullOrEmpty()) textParts.add(text)
                            }
                            "image_url" -> {
                                // Extract base64 from data:image/jpeg;base64,XXXX
                                val imageUrl = item["image_url"]
                                val url = when (imageUrl) {
                                    is Map<*, *> -> imageUrl["url"] as? String ?: ""
                                    is String -> imageUrl
                                    else -> ""
                                }
                                if (url.startsWith("data:")) {
                                    val commaIdx = url.indexOf(',')
                                    if (commaIdx > 0) {
                                        images.put(url.substring(commaIdx + 1))
                                    }
                                }
                            }
                        }
                    }

                    ollamaMsg.put("content", textParts.joinToString("\n"))
                    if (images.length() > 0) {
                        ollamaMsg.put("images", images)
                    }
                }
                else -> ollamaMsg.put("content", content?.toString() ?: "")
            }

            ollamaMessages.put(ollamaMsg)
        }

        return JSONObject().apply {
            put("model", model)
            put("messages", ollamaMessages)
            put("tools", ToolSchema.toolsArray(mode))
            put("stream", false)
            // Ollama accepts false or a level name (low/medium/high).
            put("think", if (effort.isEnabled) effort.storageValue else false)
        }
    }

    /**
     * Ollama reports its own counters in nanoseconds. Because the endpoint is
     * non-streaming we only get a total generation duration, which is reported
     * as reply time.
     */
    private fun notifyObserver(
        bodyStr: String,
        result: List<Map<String, Any?>>,
        callStartNs: Long,
    ) {
        val observer = callObserver ?: return
        val json = runCatching { JSONObject(bodyStr) }.getOrNull()
        val evalNs = json?.optLong("eval_duration", 0L) ?: 0L
        val promptNs = json?.optLong("prompt_eval_duration", 0L) ?: 0L
        val loadNs = json?.optLong("load_duration", 0L) ?: 0L
        val promptTokens = json?.takeIf { it.has("prompt_eval_count") }
            ?.optInt("prompt_eval_count")
        val completionTokens = json?.takeIf { it.has("eval_count") }
            ?.optInt("eval_count")
        val outputChars = result.sumOf { JSONObject(it).toString().length }
        observer(
            LlmCallUsage(
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                outputChars = outputChars,
                waitMs = (promptNs + loadNs) / 1_000_000,
                replyMs = evalNs / 1_000_000,
                totalMs = (System.nanoTime() - callStartNs) / 1_000_000,
            )
        )
    }

    /**
     * Parse the Ollama /api/chat response.
     *
     * Response format:
     * {
     *   "message": {
     *     "role": "assistant",
     *     "content": "...",
     *     "tool_calls": [{
     *       "function": { "name": "phone_action", "arguments": { ... } }
     *     }]
     *   }
     * }
     *
     * Note: arguments is already an object, not a JSON string.
     */
    private fun parseResponse(bodyStr: String): List<Map<String, Any?>> {
        val json = try {
            JSONObject(bodyStr)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse response JSON: ${bodyStr.take(200)}", e)
            return emptyList()
        }

        val message = json.optJSONObject("message")
        if (message == null) {
            Log.w(TAG, "No 'message' in response")
            return emptyList()
        }

        // Try tool_calls first. [T-sub-agents] Ollama may return several.
        val toolCalls = message.optJSONArray("tool_calls")
        if (toolCalls != null && toolCalls.length() > 0) {
            val parsed = mutableListOf<Map<String, Any?>>()
            for (i in 0 until toolCalls.length()) {
                val function = toolCalls.optJSONObject(i)?.optJSONObject("function") ?: continue
                // arguments is already an object in Ollama native API
                val args = function.optJSONObject("arguments")
                if (args != null) {
                    parsed.add(ResponseParser.jsonObjectToMap(args))
                    continue
                }
                // Fallback: maybe it's a string (some models/versions)
                val argsStr = function.optString("arguments", "")
                if (argsStr.isNotEmpty()) {
                    try {
                        parsed.add(ResponseParser.jsonObjectToMap(JSONObject(argsStr)))
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to parse arguments string: ${argsStr.take(200)}")
                        ResponseParser.extractFieldsFromMalformedJson(argsStr)?.let { parsed.add(it) }
                    }
                }
            }
            if (parsed.isNotEmpty()) {
                Log.d(TAG, "Parsed ${parsed.size} tool_call(s)")
                return parsed
            }
        }

        // Fallback: extract from text content
        val content = message.optString("content", "")
        if (content.isNotEmpty()) {
            Log.w(TAG, "No tool_calls, trying text fallback: ${content.take(300)}")
            return listOfNotNull(ResponseParser.extractJsonFromText(content))
        }

        Log.w(TAG, "Response has no tool_calls and no content")
        return emptyList()
    }

    /**
     * Plain text completion without tools, used for context summarization.
     */
    override suspend fun completeText(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
    ): String = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userPrompt))
            })
            put("stream", false)
            put("think", false)
            put("options", JSONObject().put("num_predict", maxTokens))
        }
        var lastError = "unknown error"

        for (attempt in 0 until MAX_RETRIES) {
            try {
                val request = Request.Builder()
                    .url("$baseUrl/api/chat")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                val response = httpClient.newCall(request).execute()
                val code = response.code
                val bodyStr = response.body?.string() ?: ""
                response.close()

                if (code !in 200..299) {
                    lastError = "HTTP $code: ${bodyStr.take(500)}"
                    if (code in 400..499) {
                        throw LLMException("Ollama summary error ($code): ${bodyStr.take(500)}")
                    }
                    if (attempt < MAX_RETRIES - 1) delay((1L shl attempt) * 1000)
                    continue
                }

                val content = JSONObject(bodyStr)
                    .optJSONObject("message")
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
                throw LLMException("Ollama summary call failed: ${e.message}")
            }
        }
        throw LLMException("Ollama summary failed: $lastError")
    }

    override fun shutdown() {
        try {
            httpClient.dispatcher.executorService.shutdown()
            httpClient.connectionPool.evictAll()
        } catch (_: Exception) {}
    }
}
