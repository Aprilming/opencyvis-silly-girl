package ai.sillygirl.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmCostEstimatorTest {

    @Test
    fun `deepseek chat prices cache hit miss and output separately`() {
        // 400k cached + 600k miss input + 100k output
        // 0.4*0.2 + 0.6*2.0 + 0.1*3.0 = 0.08 + 1.20 + 0.30 = 1.58 CNY
        val estimate = LlmCostEstimator.estimate(
            model = "deepseek-chat",
            promptTokens = 1_000_000,
            cachedTokens = 400_000,
            completionTokens = 100_000,
        )
        assertNotNull(estimate)
        assertEquals("CNY", estimate!!.currency)
        assertEquals(1.58, estimate.amount, 1e-9)
    }

    @Test
    fun `cached tokens are clamped to prompt tokens`() {
        val estimate = LlmCostEstimator.estimate(
            model = "deepseek-chat",
            promptTokens = 1_000_000,
            cachedTokens = 5_000_000,
            completionTokens = 0,
        )
        assertNotNull(estimate)
        assertEquals(0.2, estimate!!.amount, 1e-9)
    }

    @Test
    fun `negative token counts are treated as zero`() {
        val estimate = LlmCostEstimator.estimate(
            model = "deepseek-chat",
            promptTokens = -100,
            cachedTokens = -10,
            completionTokens = -5,
        )
        assertNotNull(estimate)
        assertEquals(0.0, estimate!!.amount, 1e-9)
    }

    @Test
    fun `openai and anthropic reference prices use usd`() {
        val gpt = LlmCostEstimator.estimate(
            model = "gpt-4o-mini",
            promptTokens = 1_000_000,
            cachedTokens = 0,
            completionTokens = 1_000_000,
        )
        assertNotNull(gpt)
        assertEquals("USD", gpt!!.currency)
        assertEquals(0.15 + 0.6, gpt.amount, 1e-9)

        val claude = LlmCostEstimator.estimate(
            model = "claude-3-5-sonnet",
            promptTokens = 1_000_000,
            cachedTokens = 1_000_000,
            completionTokens = 1_000_000,
        )
        assertNotNull(claude)
        assertEquals("USD", claude!!.currency)
        assertEquals(0.3 + 15.0, claude.amount, 1e-9)
    }

    @Test
    fun `provider prefixed model names still resolve`() {
        val estimate = LlmCostEstimator.estimate(
            model = "deepseek/deepseek-reasoner",
            promptTokens = 1_000_000,
            cachedTokens = 0,
            completionTokens = 0,
        )
        assertNotNull(estimate)
        assertEquals(2.0, estimate!!.amount, 1e-9)
    }

    @Test
    fun `unknown model returns null`() {
        assertNull(LlmCostEstimator.pricingFor("mystery-model-1"))
        assertNull(
            LlmCostEstimator.estimate(
                model = "mystery-model-1",
                promptTokens = 10_000,
                cachedTokens = 0,
                completionTokens = 1_000,
            )
        )
    }

    @Test
    fun `glm models use CNY reference pricing`() {
        // 1M input (no cache) + 1M output for glm-4.5: 2.0 + 8.0 = 10.0 CNY
        val estimate = LlmCostEstimator.estimate(
            model = "glm-4.5",
            promptTokens = 1_000_000,
            cachedTokens = 0,
            completionTokens = 1_000_000,
        )
        assertNotNull(estimate)
        assertEquals("CNY", estimate!!.currency)
        assertEquals(10.0, estimate.amount, 1e-9)

        val prefixed = LlmCostEstimator.estimate(
            model = "glm/glm-4.5-air",
            promptTokens = 1_000_000,
            cachedTokens = 0,
            completionTokens = 1_000_000,
        )
        assertNotNull(prefixed)
        assertEquals("CNY", prefixed!!.currency)
        assertEquals(0.8 + 2.0, prefixed.amount, 1e-9)
    }

    @Test
    fun `glm flash models are free`() {
        for (model in listOf("glm-4-flash", "glm-4.5-flash", "glm-z1-flash")) {
            val estimate = LlmCostEstimator.estimate(
                model = model,
                promptTokens = 1_000_000,
                cachedTokens = 0,
                completionTokens = 1_000_000,
            )
            assertNotNull("missing pricing for $model", estimate)
            assertEquals("CNY", estimate!!.currency)
            assertEquals(0.0, estimate.amount, 1e-9)
        }
    }

    @Test
    fun `pricing table contains required glm models`() {
        val models = listOf(
            "glm-4.5", "glm-4.5-air", "glm-4.5-flash",
            "glm-4-plus", "glm-4-air", "glm-4-flash", "glm-4-long",
            "glm-4.6", "glm-4.7", "glm-z1-air", "glm-z1-flash",
        )
        for (model in models) {
            val pricing = LlmCostEstimator.pricingFor(model)
            assertNotNull("missing pricing for $model", pricing)
            assertEquals("CNY", pricing!!.currency)
            assertTrue(pricing.cacheHitPerMillion <= pricing.cacheMissPerMillion)
            assertTrue(pricing.cacheMissPerMillion <= pricing.outputPerMillion)
        }
    }

    @Test
    fun `pricing table contains required deepseek models`() {
        for (model in listOf("deepseek-chat", "deepseek-reasoner", "deepseek-flash")) {
            val pricing = LlmCostEstimator.pricingFor(model)
            assertNotNull("missing pricing for $model", pricing)
            assertTrue(pricing!!.cacheHitPerMillion <= pricing.cacheMissPerMillion)
            assertTrue(pricing.cacheMissPerMillion <= pricing.outputPerMillion)
        }
    }
}
