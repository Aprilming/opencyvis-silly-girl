package ai.sillygirl.llm

import ai.sillygirl.db.LlmUsageRecordEntity

/** Aggregated token and cost totals for a set of LLM calls. */
data class UsageTotals(
    val calls: Int = 0,
    val promptTokens: Long = 0,
    val cachedTokens: Long = 0,
    val completionTokens: Long = 0,
    val reasoningTokens: Long = 0,
    val costByCurrency: Map<String, Double> = emptyMap(),
    val unpricedCalls: Int = 0,
) {
    val cacheMissTokens: Long get() = (promptTokens - cachedTokens).coerceAtLeast(0)
    val totalTokens: Long get() = promptTokens + completionTokens
    val hasUnpriced: Boolean get() = unpricedCalls > 0
}

/** One model/provider group inside a time window. */
data class ModelUsageSummary(
    val model: String,
    val provider: String,
    val calls: Int,
    val promptTokens: Long,
    val cachedTokens: Long,
    val completionTokens: Long,
    val reasoningTokens: Long,
    val costByCurrency: Map<String, Double> = emptyMap(),
    val unpricedCalls: Int = 0,
) {
    val cacheMissTokens: Long get() = (promptTokens - cachedTokens).coerceAtLeast(0)
    val totalTokens: Long get() = promptTokens + completionTokens
    val hasUnpriced: Boolean get() = unpricedCalls > 0

    internal val costSortValue: Double get() = costByCurrency.values.sum()
}

data class UsageSummary(
    val totals: UsageTotals = UsageTotals(),
    val byModel: List<ModelUsageSummary> = emptyList(),
)

/**
 * Pure aggregation used by the usage stats screen and its unit tests.
 * Filters records to the inclusive [startMs]..[endMs] window, groups by
 * model+provider, and sorts groups by estimated cost then total tokens.
 */
object UsageStatsAggregator {

    fun aggregate(
        records: List<LlmUsageRecordEntity>,
        startMs: Long,
        endMs: Long,
    ): UsageSummary {
        if (endMs < startMs) return UsageSummary()
        val inRange = records.filter { it.timestamp in startMs..endMs }
        if (inRange.isEmpty()) return UsageSummary()

        val totals = totalsOf(inRange)
        val byModel = inRange
            .groupBy { it.model to it.provider }
            .map { (key, group) ->
                val t = totalsOf(group)
                ModelUsageSummary(
                    model = key.first,
                    provider = key.second,
                    calls = t.calls,
                    promptTokens = t.promptTokens,
                    cachedTokens = t.cachedTokens,
                    completionTokens = t.completionTokens,
                    reasoningTokens = t.reasoningTokens,
                    costByCurrency = t.costByCurrency,
                    unpricedCalls = t.unpricedCalls,
                )
            }
            .sortedWith(
                compareByDescending<ModelUsageSummary> { it.costSortValue }
                    .thenByDescending { it.totalTokens }
                    .thenBy { it.model.lowercase() }
                    .thenBy { it.provider.lowercase() }
            )

        return UsageSummary(totals = totals, byModel = byModel)
    }

    private fun totalsOf(records: List<LlmUsageRecordEntity>): UsageTotals {
        var prompt = 0L
        var cached = 0L
        var completion = 0L
        var reasoning = 0L
        var unpriced = 0
        val costs = linkedMapOf<String, Double>()

        for (record in records) {
            prompt += record.promptTokens.coerceAtLeast(0).toLong()
            cached += record.cachedTokens.coerceAtLeast(0).toLong()
            completion += record.completionTokens.coerceAtLeast(0).toLong()
            reasoning += record.reasoningTokens.coerceAtLeast(0).toLong()
            val cost = record.estimatedCostCny
            if (cost == null) {
                unpriced++
            } else {
                val currency = record.currency.trim().ifEmpty { LlmCostEstimator.CURRENCY_CNY }
                costs[currency] = (costs[currency] ?: 0.0) + cost
            }
        }
        return UsageTotals(
            calls = records.size,
            promptTokens = prompt,
            cachedTokens = cached.coerceAtMost(prompt),
            completionTokens = completion,
            reasoningTokens = reasoning,
            costByCurrency = costs,
            unpricedCalls = unpriced,
        )
    }
}
