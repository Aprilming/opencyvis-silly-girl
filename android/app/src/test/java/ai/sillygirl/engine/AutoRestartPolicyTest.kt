package ai.sillygirl.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoRestartPolicyTest {

    @Test
    fun `retries transient failures up to five times`() {
        val network = AgentState.Error("LLM API failed after 6 attempts: timeout")
        for (attempts in 0 until AutoRestartPolicy.MAX_ATTEMPTS) {
            assertTrue("attempt $attempts", AutoRestartPolicy.shouldRestart(network, attempts))
        }
        assertFalse(AutoRestartPolicy.shouldRestart(network, AutoRestartPolicy.MAX_ATTEMPTS))
    }

    @Test
    fun `does not retry a model-declared failure`() {
        val declared = AgentState.Error("The account requires manual verification", retryable = false)
        assertFalse(AutoRestartPolicy.shouldRestart(declared, 0))
    }

    @Test
    fun `does not retry auth or configuration errors`() {
        val fatal = listOf(
            "LLM error: LLM API error (401): invalid api key",
            "Anthropic API error (403): forbidden",
            "LLM API error (404): model not found",
            "LLM API error (400): insufficient balance",
            "Base URL is empty",
        )
        for (message in fatal) {
            assertFalse(message, AutoRestartPolicy.shouldRestart(AgentState.Error(message), 0))
        }
    }

    @Test
    fun `does not retry HTTP 400 parameter errors`() {
        val fatal = listOf(
            """LLM error: LLM API error (400): {"error":{"code":"1210","message":"该模型始终思考，不支持关闭思考；请使用 low、high 或 max。"}}""",
            "LLM error: LLM API error (400): invalid reasoning_effort value",
            "LLM API error (422): unprocessable entity",
        )
        for (message in fatal) {
            assertFalse(message, AutoRestartPolicy.shouldRestart(AgentState.Error(message), 0))
        }
    }

    @Test
    fun `HTTP 400 context overflow remains restartable`() {
        assertTrue(
            AutoRestartPolicy.shouldRestart(
                AgentState.Error("LLM error: LLM API error (400): maximum context length exceeded"),
                0,
            )
        )
        assertTrue(
            AutoRestartPolicy.shouldRestart(
                AgentState.Error("LLM error: LLM API error (400): context_length_exceeded"),
                0,
            )
        )
    }

    @Test
    fun `context overflow and parse failures remain restartable`() {
        assertTrue(
            AutoRestartPolicy.shouldRestart(
                AgentState.Error(
                    "LLM error: The model's context window is full and the history could " +
                        "not be compacted further. context_length_exceeded"
                ),
                0,
            )
        )
        assertTrue(
            AutoRestartPolicy.shouldRestart(
                AgentState.Error("LLM returned no tool call"),
                0,
            )
        )
    }
}
