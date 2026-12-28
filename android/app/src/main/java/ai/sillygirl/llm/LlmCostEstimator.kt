package ai.sillygirl.llm

/** Per-million-token prices for one model, in [currency]. */
data class ModelPricing(
    val cacheHitPerMillion: Double,
    val cacheMissPerMillion: Double,
    val outputPerMillion: Double,
    val currency: String,
)

/** Result of estimating one call's cost; [amount] is in [currency]. */
data class CostEstimate(
    val amount: Double,
    val currency: String,
)

/**
 * Estimates LLM call cost from token counts.
 *
 * Cache-hit prompt tokens, cache-miss prompt tokens and output tokens are
 * priced separately. Models without a built-in price entry return null so the
 * stats screen can label them as unpriced and only count their tokens.
 */
object LlmCostEstimator {

    const val CURRENCY_CNY = "CNY"
    const val CURRENCY_USD = "USD"

    // Public list prices per 1M tokens (reference values, used for estimates only).
    private val pricingTable: Map<String, ModelPricing> = mapOf(
        // DeepSeek official API (CNY)
        "deepseek-chat" to ModelPricing(0.2, 2.0, 3.0, CURRENCY_CNY),
        "deepseek-reasoner" to ModelPricing(0.2, 2.0, 3.0, CURRENCY_CNY),
        "deepseek-flash" to ModelPricing(0.1, 1.0, 2.0, CURRENCY_CNY),
        "deepseek-v3" to ModelPricing(0.2, 2.0, 3.0, CURRENCY_CNY),
        "deepseek-r1" to ModelPricing(0.2, 2.0, 3.0, CURRENCY_CNY),

        // GLM / Zhipu official API (CNY)
        "glm-4.5" to ModelPricing(2.0, 2.0, 8.0, CURRENCY_CNY),
        "glm-4.5-air" to ModelPricing(0.8, 0.8, 2.0, CURRENCY_CNY),
        "glm-4.5-airx" to ModelPricing(4.0, 4.0, 12.0, CURRENCY_CNY),
        "glm-4.5-flash" to ModelPricing(0.0, 0.0, 0.0, CURRENCY_CNY),
        "glm-4-plus" to ModelPricing(5.0, 5.0, 5.0, CURRENCY_CNY),
        "glm-4-air" to ModelPricing(1.0, 1.0, 1.0, CURRENCY_CNY),
        "glm-4-airx" to ModelPricing(10.0, 10.0, 10.0, CURRENCY_CNY),
        "glm-4-flash" to ModelPricing(0.0, 0.0, 0.0, CURRENCY_CNY),
        "glm-4-flashx" to ModelPricing(0.1, 0.1, 0.1, CURRENCY_CNY),
        "glm-4-long" to ModelPricing(1.0, 1.0, 1.0, CURRENCY_CNY),
        "glm-4.6" to ModelPricing(2.0, 2.0, 8.0, CURRENCY_CNY),
        "glm-4.7" to ModelPricing(4.0, 4.0, 16.0, CURRENCY_CNY),
        "glm-z1-air" to ModelPricing(0.5, 0.5, 0.5, CURRENCY_CNY),
        "glm-z1-airx" to ModelPricing(5.0, 5.0, 5.0, CURRENCY_CNY),
        "glm-z1-flash" to ModelPricing(0.0, 0.0, 0.0, CURRENCY_CNY),
        "glm-z1-rumination" to ModelPricing(4.0, 4.0, 16.0, CURRENCY_CNY),

        // OpenAI reference prices (USD)
        "gpt-4o" to ModelPricing(1.25, 2.5, 10.0, CURRENCY_USD),
        "gpt-4o-mini" to ModelPricing(0.075, 0.15, 0.6, CURRENCY_USD),
        "gpt-4.1" to ModelPricing(0.5, 2.0, 8.0, CURRENCY_USD),
        "gpt-4.1-mini" to ModelPricing(0.1, 0.4, 1.6, CURRENCY_USD),
        "gpt-4.1-nano" to ModelPricing(0.025, 0.1, 0.4, CURRENCY_USD),
        "o3" to ModelPricing(0.5, 2.0, 8.0, CURRENCY_USD),
        "o3-mini" to ModelPricing(0.55, 1.1, 4.4, CURRENCY_USD),
        "o4-mini" to ModelPricing(0.175, 0.55, 2.2, CURRENCY_USD),

        // Anthropic reference prices (USD)
        "claude-3-5-sonnet" to ModelPricing(0.3, 3.0, 15.0, CURRENCY_USD),
        "claude-3-5-sonnet-20241022" to ModelPricing(0.3, 3.0, 15.0, CURRENCY_USD),
        "claude-3-5-haiku" to ModelPricing(0.08, 0.8, 4.0, CURRENCY_USD),
        "claude-sonnet-4" to ModelPricing(0.3, 3.0, 15.0, CURRENCY_USD),
        "claude-sonnet-4-20250514" to ModelPricing(0.3, 3.0, 15.0, CURRENCY_USD),
        "claude-opus-4" to ModelPricing(1.5, 15.0, 75.0, CURRENCY_USD),
        "claude-haiku-4-5" to ModelPricing(0.1, 1.0, 5.0, CURRENCY_USD),
    )

    /** Normalizes "provider/model" and case so proxies still map to the base model. */
    fun normalizeModelName(raw: String): String =
        raw.trim().lowercase().substringAfterLast('/')

    fun pricingFor(model: String): ModelPricing? =
        pricingTable[normalizeModelName(model)]

    /**
     * Estimates the call cost. Returns null when [model] is not in the price
     * table. Cached tokens are clamped to the prompt total; negative counts
     * are treated as zero.
     */
    fun estimate(
        model: String,
        promptTokens: Int,
        cachedTokens: Int,
        completionTokens: Int,
    ): CostEstimate? {
        val pricing = pricingFor(model) ?: return null
        val prompt = promptTokens.coerceAtLeast(0)
        val cached = cachedTokens.coerceAtLeast(0).coerceAtMost(prompt)
        val cacheMiss = (prompt - cached).coerceAtLeast(0)
        val completion = completionTokens.coerceAtLeast(0)

        val amount =
            cached / 1_000_000.0 * pricing.cacheHitPerMillion +
                cacheMiss / 1_000_000.0 * pricing.cacheMissPerMillion +
                completion / 1_000_000.0 * pricing.outputPerMillion
        return CostEstimate(amount = amount, currency = pricing.currency)
    }
}
