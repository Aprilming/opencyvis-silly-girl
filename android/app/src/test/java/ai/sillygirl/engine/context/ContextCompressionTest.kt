package ai.sillygirl.engine.context

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompressionTest {

    private fun conversation(pairs: Int, contentSize: Int = 800): MutableList<Map<String, Any>> {
        val messages = mutableListOf<Map<String, Any>>(
            mapOf("role" to "system", "content" to "You are an agent.")
        )
        for (i in 0 until pairs) {
            messages.add(mapOf("role" to "user", "content" to "x".repeat(contentSize)))
            messages.add(mapOf("role" to "assistant", "content" to """{"action_type":"tap","thought":"step"}"""))
        }
        return messages
    }

    private fun policy(limit: Int = 2_000) = ContextCompressionPolicy(
        enabled = true,
        contextLimitTokens = limit,
        triggerRatio = 0.70,
        hardRatio = 0.90,
        preserveRecentMessages = 4,
        minGrowthTokens = 0,
        minRangeMessages = 2,
        minRangeTokens = 1,
    )

    @Test
    fun `token estimator counts latin, cjk and images`() {
        assertEquals(2, ContextTokenEstimator.estimateText("abcdefgh"))
        assertEquals(4, ContextTokenEstimator.estimateText("你好世界"))
        assertEquals(0, ContextTokenEstimator.estimateText(""))

        val message = mapOf(
            "role" to "user",
            "content" to listOf(
                mapOf("type" to "text", "text" to "abcdefgh"),
                mapOf(
                    "type" to "image_url",
                    "image_url" to mapOf("url" to "data:image/jpeg;base64,AAAA")
                )
            )
        )
        assertEquals(2 + ContextTokenEstimator.TOKENS_PER_IMAGE, ContextTokenEstimator.estimateMessage(message))
    }

    @Test
    fun `no plan below trigger`() {
        val messages = conversation(pairs = 2)
        assertNull(ContextCompressionPlanner.plan(messages, policy(limit = 1_000_000), null))
    }

    @Test
    fun `plan ends on an assistant message and keeps the recent tail`() {
        val messages = conversation(pairs = 10)
        val plan = ContextCompressionPlanner.plan(messages, policy(), null)
        assertNotNull(plan)
        plan!!

        assertEquals(1, plan.startIndex)
        assertEquals("assistant", messages[plan.endIndex]["role"])
        assertTrue(messages.size - plan.endIndex >= 4)
        assertTrue(plan.rangeMessageCount >= 2)
        assertTrue(plan.rangeTokens > 0)
    }

    @Test
    fun `previous summary is never folded again`() {
        val messages = conversation(pairs = 10)
        messages.add(1, mapOf("role" to "user", "content" to "$CONTEXT_SUMMARY_PREFIX\nold memory"))

        val plan = ContextCompressionPlanner.plan(messages, policy(), null)
        assertNotNull(plan)
        assertEquals(2, plan!!.startIndex)
    }

    @Test
    fun `compression replaces the old range with one summary message`() = runTest {
        val messages = conversation(pairs = 10)
        val compressor = ContextCompressor(
            policy(),
            object : ContextSummarizer {
                override suspend fun summarize(transcript: String, instruction: String): String =
                    "Goal: test. Already opened settings."
            }
        )

        val result = compressor.maybeCompress(messages, "open settings")
        assertNotNull(result)
        result!!

        assertEquals(1, result.block.index)
        assertTrue(result.block.summary.contains("settings"))
        assertEquals(1, compressor.snapshot(messages, running = true).blocks.size)

        assertEquals("system", messages[0]["role"])
        assertTrue(ContextSummaryMessage.isSummaryMessage(messages[1]))
        assertEquals("assistant", messages[2]["role"])
        val summaryText = messages[1]["content"] as String
        assertTrue(summaryText.startsWith(CONTEXT_SUMMARY_PREFIX))
        assertTrue(summaryText.contains("1"))
        assertTrue(summaryText.contains("Goal: test"))
    }

    @Test
    fun `fallback summary is used when the model returns blank`() = runTest {
        val messages = conversation(pairs = 10)
        val compressor = ContextCompressor(
            policy(),
            object : ContextSummarizer {
                override suspend fun summarize(transcript: String, instruction: String): String? = null
            }
        )

        val result = compressor.maybeCompress(messages, "compare prices")
        assertNotNull(result)
        result!!
        assertTrue(result.block.usedFallback)
        assertTrue(result.block.summary.contains("compare prices"))
    }

    @Test
    fun `manual compaction bypasses the pressure gate`() = runTest {
        val messages = conversation(pairs = 10)
        val compressor = ContextCompressor(
            policy(limit = 1_000_000),
            object : ContextSummarizer {
                override suspend fun summarize(transcript: String, instruction: String): String =
                    "summary"
            }
        )

        // Far below the trigger threshold: the automatic path must do nothing.
        assertNull(compressor.maybeCompress(messages, "task"))
        // The explicit /compact path still folds the oldest safe range.
        assertNotNull(compressor.forceCompress(messages, "task"))
    }

    @Test
    fun `emergency compaction folds the tail down to the current turn`() = runTest {
        val messages = conversation(pairs = 10)
        // The live loop always has the current observation last.
        messages.add(mapOf("role" to "user", "content" to "y".repeat(800)))
        val compressor = ContextCompressor(
            policy(limit = 2_000),
            object : ContextSummarizer {
                override suspend fun summarize(transcript: String, instruction: String): String =
                    "summary"
            }
        )

        assertTrue(compressor.emergencyCompress(messages, "task"))

        // Folded below the emergency target (60% of the working window).
        assertTrue(ContextTokenEstimator.estimate(messages) <= 1_200)
        assertEquals("user", messages.last()["role"])
        assertTrue(ContextSummaryMessage.isSummaryMessage(messages[1]))
        // A summary (user turn) must be followed by an assistant turn.
        assertEquals("assistant", messages[2]["role"])
    }

    @Test
    fun `emergency compaction hard-trims when no range can be folded`() = runTest {
        val messages = mutableListOf<Map<String, Any>>(
            mapOf("role" to "system", "content" to "sys"),
            mapOf("role" to "user", "content" to "x".repeat(800)),
            mapOf("role" to "assistant", "content" to """{"action_type":"tap"}"""),
            mapOf("role" to "user", "content" to "y".repeat(800)),
        )
        val compressor = ContextCompressor(
            policy(limit = 400),
            object : ContextSummarizer {
                override suspend fun summarize(transcript: String, instruction: String): String? = null
            }
        )

        // Only one assistant turn exists and the two-message preserved tail
        // leaves no foldable range, so the emergency path must drop turns.
        assertTrue(compressor.emergencyCompress(messages, "task"))

        assertEquals("system", messages[0]["role"])
        assertEquals("user", messages.last()["role"])
        assertTrue(messages.size < 4)
    }
}
