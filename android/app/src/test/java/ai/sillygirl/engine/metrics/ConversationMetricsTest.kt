package ai.sillygirl.engine.metrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ConversationMetricsTest {

    @Test
    fun `scaling preserves bucket shares and hits the provider total`() {
        val raw = TokenBreakdown(
            systemPrompt = 1000,
            skillInjection = 200,
            toolDefinitions = 800,
            userMessages = 300,
            injected = 400,
            assistantMessages = 200,
            toolResults = 100,
        )

        val scaled = raw.scaledToPrompt(2_500)

        assertEquals(2_500L, scaled.promptTotal)
        assertEquals(167L, scaled.skillInjection)
        assertEquals(83L, scaled.toolResults)
        // The largest bucket absorbs rounding drift.
        assertEquals(833L, scaled.systemPrompt)
    }

    @Test
    fun `metrics round-trip through json`() {
        val metrics = ConversationMetrics(
            llmCalls = 3,
            promptTokens = 12_000,
            completionTokens = 900,
            reasoningTokens = 120,
            cachedTokens = 4_000,
            tokens = TokenBreakdown(
                systemPrompt = 5_000,
                skillInjection = 200,
                toolDefinitions = 2_000,
                userMessages = 300,
                injected = 2_400,
                assistantMessages = 1_600,
                toolResults = 500,
                output = 900,
            ),
            promptDetails = PromptSectionDetails(
                systemPrompt = "You are a phone agent.",
                toolDefinitions = "{\"name\":\"phone_action\"}",
                injected = "UI elements: <tree/>",
                output = "{\"action_type\":\"tap\"}",
                capturedAt = 123L,
            ),
            timing = TimingBreakdown(
                modelWaitMs = 1_200,
                modelThinkingMs = 3_000,
                modelReplyMs = 2_000,
                toolArgsMs = 500,
                toolExecutionMs = 4_000,
                userWaitMs = 800,
            ),
            tools = listOf(ToolStat("shell", count = 2, failures = 1, totalMs = 3_500)),
            compressions = listOf(
                CompressionRecord(
                    index = 1,
                    sourceMessages = 8,
                    sourceTokens = 4_000,
                    summaryTokens = 400,
                    fallback = false,
                    createdAt = 123L,
                )
            ),
            compressionEnabled = true,
            contextLimitTokens = 64_000,
            triggerTokens = 44_800,
            lastContextTokens = 12_000,
            elapsedBaseMs = 9_000,
        )

        val restored = ConversationMetrics.fromJson(metrics.toJson(now = 10_000))

        assertNotNull(restored)
        assertEquals(3, restored!!.llmCalls)
        assertEquals(12_000L, restored.promptTokens)
        assertEquals(900L, restored.tokens.output)
        assertEquals(64_000, restored.contextLimitTokens)
        assertEquals(1, restored.compressions.size)
        assertEquals("shell", restored.tools.single().name)
        assertEquals("You are a phone agent.", restored.promptDetails.systemPrompt)
        assertEquals("{\"name\":\"phone_action\"}", restored.promptDetails.toolDefinitions)
        assertEquals("UI elements: <tree/>", restored.promptDetails.injected)
        assertEquals("{\"action_type\":\"tap\"}", restored.promptDetails.output)
        assertEquals(123L, restored.promptDetails.capturedAt)
        assertEquals(9_000L, restored.elapsedMs(now = 50_000))
    }

    @Test
    fun `prompt details report emptiness`() {
        assertEquals(true, PromptSectionDetails().isEmpty)
        assertEquals(false, PromptSectionDetails(injected = "x").isEmpty)
    }

    @Test
    fun `other overhead excludes accounted phases`() {
        val metrics = ConversationMetrics(
            timing = TimingBreakdown(
                modelWaitMs = 1_000,
                modelThinkingMs = 2_000,
                modelReplyMs = 3_000,
                toolArgsMs = 500,
                toolExecutionMs = 2_500,
                userWaitMs = 1_000,
            ),
            elapsedBaseMs = 20_000,
        )

        assertEquals(20_000L, metrics.elapsedMs(now = 99_000))
        assertEquals(10_000L, metrics.otherMs(now = 99_000))
    }
}
