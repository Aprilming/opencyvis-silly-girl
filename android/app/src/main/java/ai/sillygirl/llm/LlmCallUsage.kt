package ai.sillygirl.llm

/**
 * Per-request accounting reported by an [LLMClientInterface] after a
 * successful call.
 *
 * Token counts come from the provider when it returns a `usage` block. They
 * stay null for providers/endpoints that omit it; the agent then falls back to
 * its own local estimate (see [outputChars]).
 *
 * Timing is split into the phases an agent turn can be attributed to:
 *  - [waitMs]:    request sent → first streamed event (queueing + network + TTFT)
 *  - [thinkingMs]: reasoning tokens streamed before the visible answer/tool call
 *  - [replyMs]:   visible text was streamed (a plain assistant reply)
 *  - [toolArgsMs]: the answer was a tool call and its JSON arguments streamed
 */
data class LlmCallUsage(
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val cachedTokens: Int? = null,
    /** Characters of visible answer/tool-argument text, used when usage is absent. */
    val outputChars: Int = 0,
    val waitMs: Long = 0,
    val thinkingMs: Long = 0,
    val replyMs: Long = 0,
    val toolArgsMs: Long = 0,
    val totalMs: Long = 0,
    val attempts: Int = 1,
) {
    /** Generation phases only — the part used for tokens/second. */
    val generationMs: Long get() = thinkingMs + replyMs + toolArgsMs
}
