package ai.sillygirl.engine.metrics

import ai.sillygirl.engine.context.ContextBlock
import ai.sillygirl.engine.context.ContextTokenEstimator
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Token usage split into the same buckets the context inspector shows.
 *
 * All values are estimates except [output], and the prompt-side values are
 * rescaled to the provider's reported prompt-token total when one is
 * available. Keeping the split makes "what is eating my context?" answerable
 * even though providers only report a single prompt total.
 */
data class TokenBreakdown(
    val systemPrompt: Long = 0,
    val skillInjection: Long = 0,
    val toolDefinitions: Long = 0,
    val userMessages: Long = 0,
    val injected: Long = 0,
    val assistantMessages: Long = 0,
    val toolResults: Long = 0,
    val output: Long = 0,
) {
    val promptTotal: Long
        get() = systemPrompt + skillInjection + toolDefinitions +
            userMessages + injected + assistantMessages + toolResults

    val total: Long get() = promptTotal + output

    operator fun plus(other: TokenBreakdown): TokenBreakdown = TokenBreakdown(
        systemPrompt = systemPrompt + other.systemPrompt,
        skillInjection = skillInjection + other.skillInjection,
        toolDefinitions = toolDefinitions + other.toolDefinitions,
        userMessages = userMessages + other.userMessages,
        injected = injected + other.injected,
        assistantMessages = assistantMessages + other.assistantMessages,
        toolResults = toolResults + other.toolResults,
        output = output + other.output,
    )

    /**
     * Keep the relative shares of the prompt categories but make them add up
     * exactly to [target]. The provider's `prompt_tokens` is authoritative;
     * only the local category estimate is approximate.
     */
    fun scaledToPrompt(target: Long): TokenBreakdown {
        val raw = promptTotal
        if (raw <= 0L || target <= 0L || raw == target) {
            return this
        }
        val values = longArrayOf(
            systemPrompt, skillInjection, toolDefinitions, userMessages,
            injected, assistantMessages, toolResults,
        )
        val scaled = LongArray(values.size) { i ->
            Math.round(values[i].toDouble() * target / raw)
        }
        var diff = target - scaled.sum()
        // Reconcile rounding drift on the largest bucket so no value goes
        // negative and the total is exact.
        var index = values.indices.maxByOrNull { values[it] } ?: 0
        if (scaled[index] + diff < 0) {
            index = values.indices.firstOrNull { it != index && scaled[it] >= -diff } ?: index
        }
        scaled[index] += diff
        return copy(
            systemPrompt = scaled[0].coerceAtLeast(0),
            skillInjection = scaled[1].coerceAtLeast(0),
            toolDefinitions = scaled[2].coerceAtLeast(0),
            userMessages = scaled[3].coerceAtLeast(0),
            injected = scaled[4].coerceAtLeast(0),
            assistantMessages = scaled[5].coerceAtLeast(0),
            toolResults = scaled[6].coerceAtLeast(0),
        )
    }
}

/**
 * Exact text that composed the most recent prompt, one entry per token bucket.
 *
 * The token legend shows cumulative usage, but "what was actually injected?"
 * is only meaningful for a single request, so the engine snapshots the latest
 * one here. Sections are capped by the engine to keep the metrics JSON small.
 */
data class PromptSectionDetails(
    val systemPrompt: String = "",
    val skillInjection: String = "",
    val toolDefinitions: String = "",
    val userMessages: String = "",
    val injected: String = "",
    val assistantMessages: String = "",
    val toolResults: String = "",
    val output: String = "",
    val capturedAt: Long = 0,
) {
    val isEmpty: Boolean
        get() = systemPrompt.isBlank() && skillInjection.isBlank() &&
            toolDefinitions.isBlank() && userMessages.isBlank() &&
            injected.isBlank() && assistantMessages.isBlank() &&
            toolResults.isBlank() && output.isBlank()
}

data class TimingBreakdown(
    val modelWaitMs: Long = 0,
    val modelThinkingMs: Long = 0,
    val modelReplyMs: Long = 0,
    val toolArgsMs: Long = 0,
    val toolExecutionMs: Long = 0,
    /** Time spent explicitly waiting for the user (ask_user / handoff). */
    val userWaitMs: Long = 0,
    /** Screen capture + view tree + observation overhead. */
    val observeMs: Long = 0,
    /** Prompt encoding + context compression overhead. */
    val encodeMs: Long = 0,
    /** Post-action UI settle delay (1000-2000ms per step). */
    val settleWaitMs: Long = 0,
) {
    val generationMs: Long get() = modelThinkingMs + modelReplyMs + toolArgsMs

    val accountedMs: Long
        get() = modelWaitMs + generationMs + toolExecutionMs + userWaitMs
}

data class ToolStat(
    val name: String,
    val count: Int,
    val failures: Int,
    val totalMs: Long,
)

data class CompressionRecord(
    val index: Int,
    val sourceMessages: Int,
    val sourceTokens: Int,
    val summaryTokens: Int,
    val fallback: Boolean,
    val createdAt: Long,
)

/**
 * Everything the context inspector needs for one conversation. Immutable so it
 * can travel through a StateFlow and be persisted without locking.
 */
data class ConversationMetrics(
    val llmCalls: Int = 0,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val reasoningTokens: Long = 0,
    val cachedTokens: Long = 0,
    val tokens: TokenBreakdown = TokenBreakdown(),
    /** Text of the latest request behind [tokens], for the inspector's details. */
    val promptDetails: PromptSectionDetails = PromptSectionDetails(),
    val timing: TimingBreakdown = TimingBreakdown(),
    val tools: List<ToolStat> = emptyList(),
    val compressions: List<CompressionRecord> = emptyList(),
    val compressionEnabled: Boolean = true,
    val contextLimitTokens: Int = 0,
    val triggerTokens: Int = 0,
    val lastContextTokens: Int = 0,
    /** Sum of elapsed time of previous runs in this conversation. */
    val elapsedBaseMs: Long = 0,
    /** Set while a run is active; null for a finished run. */
    val runStartedAt: Long? = null,
    val endedAt: Long? = null,
    val running: Boolean = false,
) {
    fun elapsedMs(now: Long = System.currentTimeMillis()): Long {
        val active = runStartedAt?.let { (now - it).coerceAtLeast(0L) } ?: 0L
        return elapsedBaseMs + active
    }

    /** Observation, compression and scheduling overhead not attributable above. */
    fun otherMs(now: Long = System.currentTimeMillis()): Long =
        (elapsedMs(now) - timing.accountedMs).coerceAtLeast(0L)

    /** Completion tokens per second of generation (thinking + reply + tool args). */
    fun outputTokensPerSecond(): Double =
        if (timing.generationMs <= 0L || completionTokens <= 0L) 0.0
        else completionTokens * 1000.0 / timing.generationMs

    fun finalized(now: Long = System.currentTimeMillis()): ConversationMetrics =
        copy(elapsedBaseMs = elapsedMs(now), runStartedAt = null, endedAt = now, running = false)

    // ── Persistence ─────────────────────────────────────────────────────

    fun toJson(now: Long = System.currentTimeMillis()): String = JSONObject().apply {
        put("v", 1)
        put("calls", llmCalls)
        put("prompt", promptTokens)
        put("completion", completionTokens)
        put("reasoning", reasoningTokens)
        put("cached", cachedTokens)
        put("tokens", tokens.toJson())
        put("promptDetails", promptDetails.toJson())
        put("timing", timing.toJson())
        put("tools", JSONArray().apply {
            tools.forEach { tool ->
                put(JSONObject().apply {
                    put("name", tool.name)
                    put("count", tool.count)
                    put("failures", tool.failures)
                    put("ms", tool.totalMs)
                })
            }
        })
        put("compressions", JSONArray().apply {
            compressions.forEach { record ->
                put(JSONObject().apply {
                    put("index", record.index)
                    put("messages", record.sourceMessages)
                    put("sourceTokens", record.sourceTokens)
                    put("summaryTokens", record.summaryTokens)
                    put("fallback", record.fallback)
                    put("at", record.createdAt)
                })
            }
        })
        put("compressionEnabled", compressionEnabled)
        put("contextLimit", contextLimitTokens)
        put("trigger", triggerTokens)
        put("lastContext", lastContextTokens)
        put("elapsedMs", elapsedMs(now))
        put("endedAt", endedAt ?: now)
    }.toString()

    companion object {
        fun fromJson(raw: String?): ConversationMetrics? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val json = JSONObject(raw)
                val tokens = json.optJSONObject("tokens")?.let { tokenBreakdownFromJson(it) }
                    ?: TokenBreakdown()
                val timing = json.optJSONObject("timing")?.let { timingBreakdownFromJson(it) }
                    ?: TimingBreakdown()
                val promptDetails = json.optJSONObject("promptDetails")
                    ?.let { promptSectionDetailsFromJson(it) }
                    ?: PromptSectionDetails()
                val tools = mutableListOf<ToolStat>()
                json.optJSONArray("tools")?.let { array ->
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        tools.add(
                            ToolStat(
                                name = item.optString("name"),
                                count = item.optInt("count"),
                                failures = item.optInt("failures"),
                                totalMs = item.optLong("ms"),
                            )
                        )
                    }
                }
                val compressions = mutableListOf<CompressionRecord>()
                json.optJSONArray("compressions")?.let { array ->
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        compressions.add(
                            CompressionRecord(
                                index = item.optInt("index"),
                                sourceMessages = item.optInt("messages"),
                                sourceTokens = item.optInt("sourceTokens"),
                                summaryTokens = item.optInt("summaryTokens"),
                                fallback = item.optBoolean("fallback"),
                                createdAt = item.optLong("at"),
                            )
                        )
                    }
                }
                ConversationMetrics(
                    llmCalls = json.optInt("calls"),
                    promptTokens = json.optLong("prompt"),
                    completionTokens = json.optLong("completion"),
                    reasoningTokens = json.optLong("reasoning"),
                    cachedTokens = json.optLong("cached"),
                    tokens = tokens,
                    promptDetails = promptDetails,
                    timing = timing,
                    tools = tools,
                    compressions = compressions,
                    compressionEnabled = json.optBoolean("compressionEnabled", true),
                    contextLimitTokens = json.optInt("contextLimit"),
                    triggerTokens = json.optInt("trigger"),
                    lastContextTokens = json.optInt("lastContext"),
                    elapsedBaseMs = json.optLong("elapsedMs"),
                    endedAt = json.optLong("endedAt").takeIf { it > 0 },
                )
            }.getOrNull()
        }

        fun fromBlock(block: ContextBlock): CompressionRecord = CompressionRecord(
            index = block.index,
            sourceMessages = block.sourceMessageCount,
            sourceTokens = block.sourceTokens,
            summaryTokens = block.summaryTokens,
            fallback = block.usedFallback,
            createdAt = block.createdAt,
        )
    }
}

private fun TokenBreakdown.toJson(): JSONObject = JSONObject().apply {
    put("systemPrompt", systemPrompt)
    put("skillInjection", skillInjection)
    put("toolDefinitions", toolDefinitions)
    put("userMessages", userMessages)
    put("injected", injected)
    put("assistantMessages", assistantMessages)
    put("toolResults", toolResults)
    put("output", output)
}

private fun tokenBreakdownFromJson(json: JSONObject): TokenBreakdown =
    TokenBreakdown(
        systemPrompt = json.optLong("systemPrompt"),
        skillInjection = json.optLong("skillInjection"),
        toolDefinitions = json.optLong("toolDefinitions"),
        userMessages = json.optLong("userMessages"),
        injected = json.optLong("injected"),
        assistantMessages = json.optLong("assistantMessages"),
        toolResults = json.optLong("toolResults"),
        output = json.optLong("output"),
    )

private fun PromptSectionDetails.toJson(): JSONObject = JSONObject().apply {
    put("systemPrompt", systemPrompt)
    put("skillInjection", skillInjection)
    put("toolDefinitions", toolDefinitions)
    put("userMessages", userMessages)
    put("injected", injected)
    put("assistantMessages", assistantMessages)
    put("toolResults", toolResults)
    put("output", output)
    put("capturedAt", capturedAt)
}

private fun promptSectionDetailsFromJson(json: JSONObject): PromptSectionDetails =
    PromptSectionDetails(
        systemPrompt = json.optString("systemPrompt"),
        skillInjection = json.optString("skillInjection"),
        toolDefinitions = json.optString("toolDefinitions"),
        userMessages = json.optString("userMessages"),
        injected = json.optString("injected"),
        assistantMessages = json.optString("assistantMessages"),
        toolResults = json.optString("toolResults"),
        output = json.optString("output"),
        capturedAt = json.optLong("capturedAt"),
    )

private fun TimingBreakdown.toJson(): JSONObject = JSONObject().apply {
    put("wait", modelWaitMs)
    put("thinking", modelThinkingMs)
    put("reply", modelReplyMs)
    put("toolArgs", toolArgsMs)
    put("toolExec", toolExecutionMs)
    put("userWait", userWaitMs)
    put("observe", observeMs)
    put("encode", encodeMs)
    put("settleWait", settleWaitMs)
}

private fun timingBreakdownFromJson(json: JSONObject): TimingBreakdown =
    TimingBreakdown(
        modelWaitMs = json.optLong("wait"),
        modelThinkingMs = json.optLong("thinking"),
        modelReplyMs = json.optLong("reply"),
        toolArgsMs = json.optLong("toolArgs"),
        toolExecutionMs = json.optLong("toolExec"),
        userWaitMs = json.optLong("userWait"),
        observeMs = json.optLong("observe"),
        encodeMs = json.optLong("encode"),
        settleWaitMs = json.optLong("settleWait"),
    )

/** Latest live metrics per conversation, for the context inspector. */
object ConversationMetricsStore {
    private val values = ConcurrentHashMap<Long, ConversationMetrics>()

    fun publish(conversationId: Long, metrics: ConversationMetrics) {
        if (conversationId <= 0) return
        values[conversationId] = metrics
    }

    fun get(conversationId: Long): ConversationMetrics? = values[conversationId]

    fun clear() = values.clear()
}

/** Rough output-token estimate when the provider omits a usage block. */
fun estimateOutputTokens(chars: Int): Long =
    if (chars <= 0) 0 else ((chars + 3) / 4).toLong()

/** Shared estimator for prompt buckets. */
fun estimateText(text: String): Long =
    ContextTokenEstimator.estimateText(text).toLong()

fun estimateMessage(message: Map<String, Any>): Long =
    ContextTokenEstimator.estimateMessage(message).toLong()
