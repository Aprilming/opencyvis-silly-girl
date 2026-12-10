package ai.sillygirl.engine.context

import ai.sillygirl.engine.LlmPrompts
import org.json.JSONObject

/**
 * A lightweight adaptation of the incremental "fold" compression described in
 * the billion-context project.
 *
 * Core ideas kept from the reference:
 *  - only compress the increment that has already been consumed, never the
 *    active tail;
 *  - keep every compressed range as an individually viewable summary block;
 *  - the recent working area stays raw;
 *  - compression is triggered by observed context pressure, not by a fixed
 *    message count.
 *
 * Simplifications for a phone-control agent:
 *  - summary blocks are never re-summarized (no compounding loss), they are
 *    simply carried together in one head message;
 *  - no search/decompress tools are exposed to the model; this feature is
 *    intentionally invisible apart from the settings viewer.
 */

const val CONTEXT_SUMMARY_PREFIX = "[CONTEXT_SUMMARY]"

object ContextTokenEstimator {
    /** A screenshot is roughly 800-900 prompt tokens for common vision models. */
    const val TOKENS_PER_IMAGE = 850

    fun estimateText(text: String): Int {
        if (text.isEmpty()) return 0
        var cjk = 0
        var other = 0
        for (ch in text) {
            if (isCjk(ch)) cjk++ else other++
        }
        return cjk + (other + 3) / 4
    }

    fun estimateMessage(message: Map<String, Any>): Int =
        when (val content = message["content"]) {
            is String -> estimateText(content)
            is List<*> -> content.sumOf { block ->
                if (block !is Map<*, *>) {
                    0
                } else {
                    when (block["type"]) {
                        "image_url" -> TOKENS_PER_IMAGE
                        "text" -> estimateText(block["text"] as? String ?: "")
                        else -> 0
                    }
                }
            }
            null -> 0
            else -> estimateText(content.toString())
        }

    fun estimate(messages: List<Map<String, Any>>): Int =
        messages.sumOf { estimateMessage(it) }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF ||   // CJK unified ideographs
            code in 0x3400..0x4DBF ||      // CJK extension A
            code in 0x3040..0x30FF ||      // hiragana / katakana
            code in 0xAC00..0xD7AF         // hangul syllables
    }
}

data class ContextCompressionPolicy(
    val enabled: Boolean = true,
    /** Conservative working window; the agent's text context is kept well below provider limits. */
    val contextLimitTokens: Int = DEFAULT_CONTEXT_LIMIT_TOKENS,
    val triggerRatio: Double = 0.70,
    val hardRatio: Double = 0.90,
    val preserveRecentMessages: Int = 12,
    val minGrowthTokens: Int = 4_000,
    val minRangeMessages: Int = 4,
    val minRangeTokens: Int = 1_200,
    val summaryMaxTokens: Int = 768,
) {
    val triggerTokens: Int get() = (contextLimitTokens * triggerRatio).toInt()
    val hardTokens: Int get() = (contextLimitTokens * hardRatio).toInt()

    companion object {
        const val DEFAULT_CONTEXT_LIMIT_TOKENS = 64_000
    }
}

data class CompressionPlan(
    val startIndex: Int,
    val endIndex: Int,
    val rangeTokens: Int,
    val totalTokens: Int,
) {
    val rangeMessageCount: Int get() = endIndex - startIndex
}

data class ContextBlock(
    val index: Int,
    val createdAt: Long,
    val sourceMessageCount: Int,
    val sourceTokens: Int,
    val summary: String,
    val sourcePreview: String,
    val usedFallback: Boolean,
) {
    val summaryTokens: Int get() = ContextTokenEstimator.estimateText(summary)
}

data class ContextSnapshot(
    val enabled: Boolean,
    val running: Boolean,
    val estimatedTokens: Int,
    val contextLimitTokens: Int,
    val triggerTokens: Int,
    val lastCompressedAt: Long?,
    val blocks: List<ContextBlock>,
) {
    val usagePercent: Int
        get() = if (contextLimitTokens <= 0) 0
        else ((estimatedTokens.toLong() * 100) / contextLimitTokens).toInt().coerceIn(0, 999)
}

data class ContextCompressionResult(
    val block: ContextBlock,
    val plan: CompressionPlan,
)

/** Implemented by callers that can ask a model for a text-only summary. */
interface ContextSummarizer {
    suspend fun summarize(transcript: String, instruction: String): String?
}

object ContextCompressionPlanner {

    /**
     * Returns the oldest raw range safe to fold, or null when there is no
     * pressure / no useful range.
     *
     * The resulting [CompressionPlan.endIndex] always points at an assistant
     * message (or the end of the raw area) so that inserting one summary user
     * message before it preserves strict user/assistant alternation — required
     * by the Anthropic Messages API.
     */
    fun plan(
        messages: List<Map<String, Any>>,
        policy: ContextCompressionPolicy,
        lastPostCompressionTokens: Int?,
        force: Boolean = false,
    ): CompressionPlan? {
        if (!policy.enabled || messages.size < 3) return null

        val totalTokens = ContextTokenEstimator.estimate(messages)
        if (!force) {
            if (totalTokens < policy.triggerTokens) return null

            val emergency = totalTokens >= policy.hardTokens
            if (!emergency && lastPostCompressionTokens != null &&
                totalTokens - lastPostCompressionTokens < policy.minGrowthTokens
            ) {
                return null
            }
        }

        val start = firstRawMessageIndex(messages)
        val safeEndExclusive = messages.size - policy.preserveRecentMessages
        if (safeEndExclusive <= start) return null

        var endExclusive = -1
        for (i in safeEndExclusive downTo start + 1) {
            if (messages[i]["role"] == "assistant") {
                endExclusive = i
                break
            }
        }
        if (endExclusive <= start) return null

        val rangeTokens = ContextTokenEstimator.estimate(messages.subList(start, endExclusive))
        if (endExclusive - start < policy.minRangeMessages) return null
        if (rangeTokens < policy.minRangeTokens) return null

        return CompressionPlan(start, endExclusive, rangeTokens, totalTokens)
    }

    /** Index of the first message after any leading summary message(s). */
    fun firstRawMessageIndex(messages: List<Map<String, Any>>): Int {
        var i = 1
        while (i < messages.size && ContextSummaryMessage.isSummaryMessage(messages[i])) {
            i++
        }
        return i
    }
}

object ContextSummaryMessage {
    fun isSummaryMessage(message: Map<String, Any>): Boolean {
        if (message["role"] != "user") return false
        val content = message["content"] as? String ?: return false
        return content.startsWith(CONTEXT_SUMMARY_PREFIX)
    }

    fun render(blocks: List<ContextBlock>): String {
        val zh = LlmPrompts.isChinese()
        return buildString {
            appendLine(CONTEXT_SUMMARY_PREFIX)
            appendLine(
                if (zh) {
                    "以下是被压缩的较早对话记忆（由系统自动生成）。请把它当作你已经执行过的历史，从当前屏幕继续任务，不要重复已完成的步骤。"
                } else {
                    "The earlier conversation below was compressed into memory blocks. Treat it as history you already executed and continue from the current screen; do not repeat completed steps."
                }
            )
            for (block in blocks) {
                appendLine()
                appendLine(
                    if (zh) {
                        "## 摘要块 ${block.index}（替代 ${block.sourceMessageCount} 条消息，约 ${block.sourceTokens} tokens）"
                    } else {
                        "## Summary block ${block.index} (replaces ${block.sourceMessageCount} messages, ~${block.sourceTokens} tokens)"
                    }
                )
                appendLine(block.summary)
            }
        }.trimEnd()
    }
}

class ContextCompressor(
    private val policy: ContextCompressionPolicy,
    private val summarizer: ContextSummarizer,
) {
    companion object {
        private const val MAX_SUMMARY_CHARS = 4_000
        private const val MAX_TRANSCRIPT_CHARS = 48_000
        private const val MAX_MESSAGE_CHARS = 3_000
        private const val MAX_FALLBACK_STEPS = 12

        /** Keep only the current turn plus its immediate predecessor. */
        private const val EMERGENCY_PRESERVE_RECENT_MESSAGES = 2
        /** Compress below 60% so there is room for several more steps. */
        private const val EMERGENCY_TARGET_RATIO = 0.60
        /** When the estimate is already low, still shrink the rejected prompt. */
        private const val EMERGENCY_SHRINK_RATIO = 0.60
        private const val EMERGENCY_MAX_FOLDS = 8
    }

    private val blocks = mutableListOf<ContextBlock>()
    private var lastPostCompressionTokens: Int? = null
    private var lastCompressedAt: Long? = null
    private var nextBlockIndex = 1

    fun snapshot(messages: List<Map<String, Any>>, running: Boolean): ContextSnapshot =
        ContextSnapshot(
            enabled = policy.enabled,
            running = running,
            estimatedTokens = ContextTokenEstimator.estimate(messages),
            contextLimitTokens = policy.contextLimitTokens,
            triggerTokens = policy.triggerTokens,
            lastCompressedAt = lastCompressedAt,
            blocks = blocks.toList(),
        )

    /** True when the next [maybeCompress] call would fold a range. */
    fun needsCompression(messages: List<Map<String, Any>>): Boolean =
        ContextCompressionPlanner.plan(messages, policy, lastPostCompressionTokens) != null

    /**
     * Compress the oldest safe range in place when the context is under
     * pressure. Returns null when nothing was compressed (no pressure, growth
     * gate not met, or no assistant boundary available).
     */
    suspend fun maybeCompress(
        messages: MutableList<Map<String, Any>>,
        instruction: String,
    ): ContextCompressionResult? = compress(messages, instruction, force = false)

    /** Manual `/compact`: bypass the pressure/growth gates but still keep the recent tail. */
    suspend fun forceCompress(
        messages: MutableList<Map<String, Any>>,
        instruction: String,
    ): ContextCompressionResult? = compress(messages, instruction, force = true)

    /**
     * Last-resort compaction used when the provider has already rejected a
     * request because the prompt exceeded its context window.
     *
     * [forceCompress] preserves the recent working tail and can therefore stop
     * helping when the tail itself is over budget. This path:
     *  1. folds the oldest ranges with a much smaller preserved tail;
     *  2. if that is still not enough, drops the oldest raw turns (never the
     *     current turn) until the estimate is back under the emergency target.
     *
     * Returns true when the message list actually changed.
     */
    suspend fun emergencyCompress(
        messages: MutableList<Map<String, Any>>,
        instruction: String,
    ): Boolean {
        val currentTokens = ContextTokenEstimator.estimate(messages)
        // The provider already rejected this prompt, so its real token count is
        // higher than our estimate. Always aim to shrink by a meaningful amount
        // instead of merely meeting the nominal working-window ratio.
        val target = minOf(
            (policy.contextLimitTokens * EMERGENCY_TARGET_RATIO).toInt(),
            (currentTokens * EMERGENCY_SHRINK_RATIO).toInt(),
        ).coerceAtLeast(1)
        val aggressive = policy.copy(
            preserveRecentMessages = EMERGENCY_PRESERVE_RECENT_MESSAGES,
            minGrowthTokens = 0,
            minRangeMessages = 2,
            minRangeTokens = 1,
        )

        var changed = false
        var folds = 0
        while (folds < EMERGENCY_MAX_FOLDS &&
            ContextTokenEstimator.estimate(messages) > target
        ) {
            val result = compress(
                messages,
                instruction,
                force = true,
                effectivePolicy = aggressive,
            ) ?: break
            changed = true
            folds++
        }

        if (hardTrimToTarget(messages, target)) changed = true

        lastPostCompressionTokens = ContextTokenEstimator.estimate(messages)
        if (changed) lastCompressedAt = System.currentTimeMillis()
        return changed
    }

    private suspend fun compress(
        messages: MutableList<Map<String, Any>>,
        instruction: String,
        force: Boolean,
        effectivePolicy: ContextCompressionPolicy = policy,
    ): ContextCompressionResult? {
        val plan = ContextCompressionPlanner.plan(
            messages, effectivePolicy, lastPostCompressionTokens, force
        ) ?: return null

        val source = messages.subList(plan.startIndex, plan.endIndex).toList()
        val transcript = renderTranscript(source)
        val modelSummary = try {
            summarizer.summarize(transcript, instruction)?.trim()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val usedFallback = modelSummary.isNullOrBlank()
        val summary = if (usedFallback) {
            fallbackSummary(source, instruction)
        } else {
            modelSummary!!.take(MAX_SUMMARY_CHARS)
        }

        val block = ContextBlock(
            index = nextBlockIndex++,
            createdAt = System.currentTimeMillis(),
            sourceMessageCount = plan.rangeMessageCount,
            sourceTokens = plan.rangeTokens,
            summary = summary,
            sourcePreview = renderSourcePreview(source),
            usedFallback = usedFallback,
        )
        blocks.add(block)

        val summaryMessage = mapOf(
            "role" to "user",
            "content" to ContextSummaryMessage.render(blocks),
        )
        val start = plan.startIndex
        repeat(plan.endIndex - plan.startIndex) { messages.removeAt(start) }
        if (start > 0 && ContextSummaryMessage.isSummaryMessage(messages[start - 1])) {
            messages[start - 1] = summaryMessage
        } else {
            messages.add(start, summaryMessage)
        }

        lastPostCompressionTokens = ContextTokenEstimator.estimate(messages)
        lastCompressedAt = System.currentTimeMillis()
        return ContextCompressionResult(block, plan)
    }

    /**
     * Drop the oldest raw turns until [target] is met, preserving the head
     * (system + summary blocks), the current turn, and the role alternation
     * providers such as Anthropic require.
     *
     * This intentionally loses detail: it only runs after folding has stopped
     * helping and the alternative is the provider rejecting every request.
     */
    private fun hardTrimToTarget(
        messages: MutableList<Map<String, Any>>,
        target: Int,
    ): Boolean {
        if (ContextTokenEstimator.estimate(messages) <= target) return false
        var changed = false

        val headEnd = ContextCompressionPlanner.firstRawMessageIndex(messages)
        if (headEnd >= messages.size) return false
        val hasSummary = (0 until headEnd).any {
            ContextSummaryMessage.isSummaryMessage(messages[it])
        }
        val requiredFirstRole = if (hasSummary) "assistant" else "user"
        // A summary turn must be followed by an assistant; without one the
        // conversation may fall back to just the current user turn.
        val minTailMessages = if (hasSummary) 2 else 1

        while (messages.size - headEnd > minTailMessages &&
            ContextTokenEstimator.estimate(messages) > target
        ) {
            messages.removeAt(headEnd)
            changed = true
            // After removing a turn the next raw message may have the wrong
            // role for the provider's strict alternation; skip until it fits.
            while (messages.size - headEnd > minTailMessages &&
                messages[headEnd]["role"] != requiredFirstRole
            ) {
                messages.removeAt(headEnd)
            }
        }
        return changed
    }

    private fun renderTranscript(messages: List<Map<String, Any>>): String {
        val rendered = messages.mapNotNull { message ->
            val role = message["role"] as? String ?: return@mapNotNull null
            if (role == "system") return@mapNotNull null
            val text = extractText(message)
            if (text.isBlank()) return@mapNotNull null
            val label = role.uppercase()
            "$label: ${text.take(MAX_MESSAGE_CHARS)}"
        }
        if (rendered.isEmpty()) return ""
        val joined = rendered.joinToString("\n\n")
        if (joined.length <= MAX_TRANSCRIPT_CHARS) return joined

        // Keep the opening (task / early constraints) and the most recent tail.
        val first = rendered.first()
        val headBudget = first.length + 64
        val tail = StringBuilder()
        for (i in rendered.lastIndex downTo 1) {
            val item = rendered[i]
            if (tail.length + item.length + 2 > MAX_TRANSCRIPT_CHARS - headBudget) break
            if (tail.isNotEmpty()) tail.insert(0, "\n\n")
            tail.insert(0, item)
        }
        return buildString {
            append(first)
            append("\n\n... (middle steps omitted) ...\n\n")
            append(tail)
        }
    }

    private fun extractText(message: Map<String, Any>): String =
        when (val content = message["content"]) {
            is String -> content
            is List<*> -> content.mapNotNull { block ->
                if (block !is Map<*, *>) return@mapNotNull null
                when (block["type"]) {
                    "text" -> block["text"] as? String
                    "image_url" -> "[screenshot]"
                    else -> null
                }
            }.joinToString("\n")
            null -> ""
            else -> content.toString()
        }

    private fun renderSourcePreview(messages: List<Map<String, Any>>): String =
        renderTranscript(messages).take(1_500)

    private fun fallbackSummary(messages: List<Map<String, Any>>, instruction: String): String {
        val zh = LlmPrompts.isChinese()
        val steps = messages.mapNotNull { message ->
            if (message["role"] != "assistant") return@mapNotNull null
            val raw = message["content"] as? String ?: return@mapNotNull null
            val obj = try {
                JSONObject(raw)
            } catch (_: Exception) {
                return@mapNotNull null
            }
            val action = obj.optString("action_type").ifBlank { "unknown" }
            val thought = obj.optString("thought").take(160)
            val note = obj.optString("note").take(120)
            buildString {
                append(action)
                if (thought.isNotBlank()) append(": ").append(thought)
                if (note.isNotBlank()) append(" [").append(note).append(']')
            }
        }.takeLast(MAX_FALLBACK_STEPS)

        return buildString {
            appendLine(
                if (zh) "（模型摘要不可用，以下为自动生成的确定性摘要。）"
                else "(Model summary unavailable; deterministic summary follows.)"
            )
            append(if (zh) "任务目标：" else "Task: ").append(instruction.take(600))
            if (steps.isNotEmpty()) {
                appendLine()
                appendLine(if (zh) "最近执行过的步骤：" else "Recently executed steps:")
                for (step in steps) appendLine("- $step")
            }
        }.trimEnd()
    }
}

/** Process-wide holder so the settings screen can inspect the latest run. */
object ContextCompressionStore {
    @Volatile
    private var snapshot: ContextSnapshot? = null

    @Synchronized
    fun publish(value: ContextSnapshot) {
        snapshot = value
    }

    @Synchronized
    fun latest(): ContextSnapshot? = snapshot

    @Synchronized
    fun clear() {
        snapshot = null
    }
}
