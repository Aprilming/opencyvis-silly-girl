package ai.sillygirl.llm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LLMExceptionTest {

    @Test
    fun `detects common provider context-overflow messages`() {
        assertTrue(
            LLMException(
                "LLM API error (400): {\"error\":{\"code\":\"context_length_exceeded\"," +
                    "\"message\":\"This model's maximum context length is 65536 tokens\"}}"
            ).isContextOverflow
        )
        assertTrue(
            LLMException(
                "Anthropic API error (400): prompt is too long: 210000 tokens > 200000 maximum"
            ).isContextOverflow
        )
        assertTrue(
            LLMException("Ollama API error (400): input is too long for this model").isContextOverflow
        )
        assertTrue(
            LLMException("LLM API error (400): your request exceeded the token limit").isContextOverflow
        )
        assertTrue(
            LLMException("LLM API error (400): Range of input length should be [1, 30720]").isContextOverflow
        )
    }

    @Test
    fun `does not treat auth or parameter errors as overflow`() {
        assertFalse(LLMException("LLM API error (401): invalid api key").isContextOverflow)
        assertFalse(LLMException("LLM API error (400): max_tokens is too large").isContextOverflow)
        assertFalse(LLMException("Cannot parse LLM streaming response").isContextOverflow)
        assertFalse(LLMException("LLM API error (429): rate limited").isContextOverflow)
    }
}
