package ai.sillygirl.llm

import ai.sillygirl.db.LlmUsageRecordEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageStatsAggregatorTest {

    private fun record(
        timestamp: Long,
        model: String = "deepseek-chat",
        provider: String = "deepseek",
        prompt: Int = 1000,
        cached: Int = 0,
        completion: Int = 100,
        reasoning: Int = 0,
        cost: Double? = 0.01,
        currency: String = "CNY",
    ) = LlmUsageRecordEntity(
        timestamp = timestamp,
        conversationId = 1L,
        provider = provider,
        baseUrl = "https://api.deepseek.com",
        model = model,
        promptTokens = prompt,
        cachedTokens = cached,
        completionTokens = completion,
        reasoningTokens = reasoning,
        estimatedCostCny = cost,
        currency = currency,
    )

    @Test
    fun `filters to inclusive time range and sums totals`() {
        val records = listOf(
            record(1000, prompt = 100, cached = 20, completion = 10, reasoning = 4, cost = 0.5),
            record(2000, prompt = 200, cached = 50, completion = 20, reasoning = 6, cost = 0.75),
            record(3000, prompt = 999, cost = 9.0),
        )

        val summary = UsageStatsAggregator.aggregate(records, startMs = 1000, endMs = 2000)

        assertEquals(2, summary.totals.calls)
        assertEquals(300L, summary.totals.promptTokens)
        assertEquals(70L, summary.totals.cachedTokens)
        assertEquals(230L, summary.totals.cacheMissTokens)
        assertEquals(30L, summary.totals.completionTokens)
        assertEquals(10L, summary.totals.reasoningTokens)
        assertEquals(330L, summary.totals.totalTokens)
        assertEquals(1.25, summary.totals.costByCurrency["CNY"]!!, 1e-9)
        assertEquals(0, summary.totals.unpricedCalls)
        assertFalse(summary.totals.hasUnpriced)
    }

    @Test
    fun `groups by model and provider and sorts by cost then tokens`() {
        val records = listOf(
            record(1000, model = "deepseek-chat", provider = "deepseek", cost = 0.10, prompt = 100, completion = 10),
            record(1000, model = "deepseek-chat", provider = "deepseek", cost = 0.20, prompt = 200, completion = 20),
            record(1000, model = "gpt-4o-mini", provider = "openai", cost = 0.90, currency = "USD", prompt = 50, completion = 5),
            record(1000, model = "unknown-model", provider = "proxy", cost = null, prompt = 1000, completion = 100),
            record(1000, model = "gpt-4o-mini", provider = "proxy2", cost = 0.90, currency = "USD", prompt = 10, completion = 1),
        )

        val summary = UsageStatsAggregator.aggregate(records, 0, 2000)

        assertEquals(5, summary.totals.calls)
        assertEquals(1, summary.totals.unpricedCalls)

        // Same model under different providers stays in separate groups.
        assertEquals(4, summary.byModel.size)
        assertEquals(1, summary.byModel.count { it.model == "gpt-4o-mini" && it.provider == "openai" })
        assertEquals(1, summary.byModel.count { it.model == "gpt-4o-mini" && it.provider == "proxy2" })
        assertEquals(1, summary.byModel.count { it.model == "deepseek-chat" })
        assertEquals(1, summary.byModel.count { it.model == "unknown-model" })

        val deepseek = summary.byModel.first { it.model == "deepseek-chat" }
        assertEquals(2, deepseek.calls)
        assertEquals(300L, deepseek.promptTokens)
        assertEquals(30L, deepseek.completionTokens)
        assertEquals(0.30, deepseek.costByCurrency["CNY"]!!, 1e-9)

        val unknown = summary.byModel.first { it.model == "unknown-model" }
        assertEquals(1, unknown.unpricedCalls)
        assertTrue(unknown.hasUnpriced)
        assertTrue(unknown.costByCurrency.isEmpty())

        // Sorted by cost descending: 0.90 USD groups first, then 0.30, then unpriced.
        assertTrue(summary.byModel[0].costByCurrency["USD"] == 0.90)
        assertTrue(summary.byModel[1].costByCurrency["USD"] == 0.90)
        assertEquals("deepseek-chat", summary.byModel[2].model)
        assertEquals("unknown-model", summary.byModel[3].model)
    }

    @Test
    fun `multiple currencies are kept separate`() {
        val records = listOf(
            record(1000, model = "deepseek-chat", currency = "CNY", cost = 1.5),
            record(1000, model = "gpt-4o", currency = "USD", cost = 0.25),
            record(1000, model = "deepseek-chat", currency = "CNY", cost = 0.5),
        )

        val summary = UsageStatsAggregator.aggregate(records, 0, 2000)

        assertEquals(2.0, summary.totals.costByCurrency["CNY"]!!, 1e-9)
        assertEquals(0.25, summary.totals.costByCurrency["USD"]!!, 1e-9)
    }

    @Test
    fun `empty or inverted range yields empty summary`() {
        val records = listOf(record(1000))
        assertTrue(UsageStatsAggregator.aggregate(records, 2000, 1000).byModel.isEmpty())
        assertEquals(0, UsageStatsAggregator.aggregate(records, 0, 500).totals.calls)
        assertTrue(UsageStatsAggregator.aggregate(emptyList(), 0, 2000).byModel.isEmpty())
    }
}
