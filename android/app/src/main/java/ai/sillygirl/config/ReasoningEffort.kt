package ai.sillygirl.config

/**
 * How much hidden reasoning ("thinking") the model may spend before answering.
 *
 * Providers expose this differently:
 * - OpenAI-compatible APIs: `reasoning_effort`
 * - Anthropic: extended-thinking `budget_tokens`
 * - Ollama: `think` (boolean or low/medium/high)
 * - Kimi: `thinking.type` (enabled/disabled only)
 *
 * The app maps every level onto whatever the active provider supports, so a
 * level can collapse to just "on" for providers without graded budgets.
 */
enum class ReasoningEffort(val storageValue: String) {
    OFF("off"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high");

    val isEnabled: Boolean
        get() = this != OFF

    /** Maximum completion tokens that leave room for reasoning + a tool call. */
    val outputTokenBudget: Int
        get() = when (this) {
            OFF -> 1024
            LOW -> 2048
            MEDIUM -> 4096
            HIGH -> 8192
        }

    /**
     * Anthropic extended-thinking budget. Anthropic requires at least 1024
     * tokens and a `max_tokens` strictly greater than the budget.
     */
    val anthropicBudgetTokens: Int
        get() = when (this) {
            OFF -> 0
            LOW -> 1024
            MEDIUM -> 2048
            HIGH -> 4096
        }

    companion object {
        /** Matches the pre-existing behaviour: no reasoning params are sent. */
        val DEFAULT = OFF

        fun fromStorage(value: String?): ReasoningEffort =
            entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }
}
