package ai.sillygirl.engine

import ai.sillygirl.llm.LLMException

/**
 * Decides whether a stopped run should be restarted automatically.
 *
 * The service restarts the same instruction at most [MAX_ATTEMPTS] times.
 * Only transient failures qualify: authentication, model configuration and
 * quota errors would fail identically on every attempt, and a model-declared
 * `fail` action is a deliberate result rather than an interruption.
 */
object AutoRestartPolicy {

    const val MAX_ATTEMPTS = 5

    /**
     * Provider messages that cannot be fixed by simply running the task again.
     * Kept narrow: a context-overflow error is deliberately restartable, since
     * a fresh run rebuilds a much shorter history from the conversation table.
     */
    private val NON_RETRYABLE_HINTS = listOf(
        "api error (400",
        "api error (401",
        "api error (403",
        "api error (404",
        "api error (422",
        "invalid api key",
        "invalid_api_key",
        "unauthorized",
        "authentication failed",
        "insufficient balance",
        "insufficient quota",
        "quota exceeded",
        "billing",
        "model not found",
        "no such model",
        "base url is empty",
        "invalid base url",
        "api key is empty",
        "missing api key",
    )

    fun shouldRestart(state: AgentState.Error, attemptsMade: Int): Boolean =
        state.retryable &&
            attemptsMade < MAX_ATTEMPTS &&
            !isNonRetryableMessage(state.message)

    fun isNonRetryableMessage(message: String): Boolean {
        val text = message.lowercase()
        // A full context window is often reported as HTTP 400, but a fresh run
        // rebuilds a shorter history, so keep that case restartable.
        if (LLMException.looksLikeContextOverflow(message) ||
            "context window is full" in text
        ) {
            return false
        }
        return NON_RETRYABLE_HINTS.any { it in text }
    }
}
