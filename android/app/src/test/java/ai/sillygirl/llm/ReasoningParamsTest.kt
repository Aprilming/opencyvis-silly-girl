package ai.sillygirl.llm

import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.config.ReasoningEffort
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Verifies that the selected reasoning effort reaches each provider's native
 * request field, and that OFF leaves generic OpenAI-compatible requests
 * untouched.
 */
class ReasoningParamsTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = "http://localhost:${server.port}"

    private fun openAiSse(): String {
        val event = JSONObject().apply {
            put("type", "response.function_call_arguments.done")
            put(
                "arguments",
                """{"thought":"ok","action_type":"ask_user","question":"q","completed":false}"""
            )
        }
        return "data: $event\n\ndata: [DONE]\n\n"
    }

    private fun anthropicSse(): String {
        val start = JSONObject().apply {
            put("type", "content_block_start")
            put("index", 0)
            put("content_block", JSONObject().put("type", "tool_use").put("id", "t").put("name", "phone_action"))
        }
        val delta = JSONObject().apply {
            put("type", "content_block_delta")
            put("index", 0)
            put("delta", JSONObject().apply {
                put("type", "input_json_delta")
                put(
                    "partial_json",
                    """{"thought":"ok","action_type":"ask_user","question":"q","completed":false}"""
                )
            })
        }
        val stop = JSONObject().put("type", "message_stop")
        return "data: $start\ndata: $delta\ndata: $stop\n\n"
    }

    @Test
    fun `OpenAI-compatible request carries reasoning_effort and room for thinking`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
        val client = LLMClient(
            apiKey = "k",
            model = "reasoning-model",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_OPENAI,
            reasoningEffort = { ReasoningEffort.MEDIUM },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("medium", body.getString("reasoning_effort"))
        assertEquals(ReasoningEffort.MEDIUM.outputTokenBudget, body.getInt("max_tokens"))
        client.shutdown()
    }

    @Test
    fun `OpenAI-compatible OFF sends no reasoning_effort`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
        val client = LLMClient(
            apiKey = "k",
            model = "reasoning-model",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_OPENAI,
            reasoningEffort = { ReasoningEffort.OFF },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(body.has("reasoning_effort"))
        client.shutdown()
    }

    @Test
    fun `Kimi uses its thinking toggle instead of reasoning_effort`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
        val client = LLMClient(
            apiKey = "k",
            model = "kimi-k2.6",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_KIMI,
            reasoningEffort = { ReasoningEffort.HIGH },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("enabled", body.getJSONObject("thinking").getString("type"))
        assertFalse(body.has("reasoning_effort"))
        client.shutdown()
    }

    @Test
    fun `Kimi OFF disables thinking`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
        val client = LLMClient(
            apiKey = "k",
            model = "kimi-k2.6",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_KIMI,
            reasoningEffort = { ReasoningEffort.OFF },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        client.shutdown()
    }

    @Test
    fun `Qwen uses enable_thinking and a budget`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
        val client = LLMClient(
            apiKey = "k",
            model = "qwen3-32b",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_OPENAI,
            reasoningEffort = { ReasoningEffort.LOW },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertTrue(body.getBoolean("enable_thinking"))
        assertEquals(ReasoningEffort.LOW.anthropicBudgetTokens, body.getInt("thinking_budget"))
        client.shutdown()
    }

    @Test
    fun `Anthropic enables extended thinking with a valid budget`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(anthropicSse()))
        val client = AnthropicClient(
            apiKey = "k",
            model = "claude-test",
            baseUrl = baseUrl(),
            reasoningEffort = { ReasoningEffort.MEDIUM },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("enabled", body.getJSONObject("thinking").getString("type"))
        assertEquals(
            ReasoningEffort.MEDIUM.anthropicBudgetTokens,
            body.getJSONObject("thinking").getInt("budget_tokens"),
        )
        assertTrue(body.getInt("max_tokens") > body.getJSONObject("thinking").getInt("budget_tokens"))
        // Forced tool use is incompatible with extended thinking.
        assertEquals("auto", body.getJSONObject("tool_choice").getString("type"))
        client.shutdown()
    }

    @Test
    fun `Anthropic OFF keeps forced tool use and no thinking block`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(anthropicSse()))
        val client = AnthropicClient(
            apiKey = "k",
            model = "claude-test",
            baseUrl = baseUrl(),
            reasoningEffort = { ReasoningEffort.OFF },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(body.has("thinking"))
        assertEquals("any", body.getJSONObject("tool_choice").getString("type"))
        client.shutdown()
    }

    @Test
    fun `Ollama passes the requested think level`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(ollamaResponse()))
        val client = OllamaClient(
            model = "gpt-oss",
            baseUrl = baseUrl(),
            reasoningEffort = { ReasoningEffort.HIGH },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("high", body.getString("think"))
        client.shutdown()
    }

    @Test
    fun `Ollama OFF disables thinking`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(ollamaResponse()))
        val client = OllamaClient(
            model = "gpt-oss",
            baseUrl = baseUrl(),
            reasoningEffort = { ReasoningEffort.OFF },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(body.getBoolean("think"))
        client.shutdown()
    }

    @Test
    fun `GLM maps reasoning effort to low high and omits OFF`() = runTest {
        val expectations = listOf(
            ReasoningEffort.OFF to null,
            ReasoningEffort.LOW to "low",
            ReasoningEffort.MEDIUM to "high",
            ReasoningEffort.HIGH to "high",
        )
        for ((effort, expected) in expectations) {
            server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
            val client = LLMClient(
                apiKey = "k",
                model = "glm-4.7",
                baseUrl = baseUrl(),
                provider = ConfigRepository.PROVIDER_GLM,
                reasoningEffort = { effort },
            )

            client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

            val body = JSONObject(server.takeRequest().body.readUtf8())
            if (expected == null) {
                assertFalse("GLM OFF must not send reasoning_effort", body.has("reasoning_effort"))
                assertFalse("GLM OFF must not send thinking", body.has("thinking"))
            } else {
                assertEquals(expected, body.getString("reasoning_effort"))
            }
            assertFalse("GLM never uses enable_thinking", body.has("enable_thinking"))
            client.shutdown()
        }
    }

    @Test
    fun `glm model name triggers GLM mapping for any provider`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
        val client = LLMClient(
            apiKey = "k",
            model = "GLM-4.7",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_OPENAI,
            reasoningEffort = { ReasoningEffort.MEDIUM },
        )

        client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("high", body.getString("reasoning_effort"))
        client.shutdown()
    }

    @Test
    fun `GLM 400 always-thinking error retries once with low effort`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"error":{"code":"1210","message":"该模型始终思考，不支持关闭思考；请使用 low、high 或 max。"}}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
        val client = LLMClient(
            apiKey = "k",
            model = "glm-4.7",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_GLM,
            reasoningEffort = { ReasoningEffort.OFF },
        )

        val results = client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        assertEquals(1, results.size)
        val first = JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(first.has("reasoning_effort"))
        val second = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("low", second.getString("reasoning_effort"))
        assertFalse(second.has("thinking"))
        client.shutdown()
    }

    @Test
    fun `400 unsupported reasoning_effort retries once without reasoning params`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"error":{"message":"invalid reasoning_effort value"}}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
        val client = LLMClient(
            apiKey = "k",
            model = "reasoning-model",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_OPENAI,
            reasoningEffort = { ReasoningEffort.MEDIUM },
        )

        val results = client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        assertEquals(1, results.size)
        val first = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("medium", first.getString("reasoning_effort"))
        val second = JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(second.has("reasoning_effort"))
        client.shutdown()
    }

    @Test
    fun `400 unsupported thinking block retries once without thinking`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"error":{"message":"unknown parameter: thinking"}}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(openAiSse()))
        val client = LLMClient(
            apiKey = "k",
            model = "kimi-k2.6",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_KIMI,
            reasoningEffort = { ReasoningEffort.HIGH },
        )

        val results = client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))

        assertEquals(1, results.size)
        val first = JSONObject(server.takeRequest().body.readUtf8())
        assertTrue(first.has("thinking"))
        val second = JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(second.has("thinking"))
        client.shutdown()
    }

    @Test
    fun `reasoning fallback is attempted at most once`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"error":{"message":"invalid reasoning_effort value"}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"error":{"message":"invalid reasoning_effort value"}}"""
            )
        )
        val client = LLMClient(
            apiKey = "k",
            model = "reasoning-model",
            baseUrl = baseUrl(),
            provider = ConfigRepository.PROVIDER_OPENAI,
            reasoningEffort = { ReasoningEffort.MEDIUM },
        )

        var failed = false
        try {
            client.chatWithToolsBatch(listOf(mapOf("role" to "user", "content" to "go")))
        } catch (e: LLMException) {
            failed = true
        }
        assertTrue("Expected LLMException after the one-shot fallback", failed)
        assertEquals(2, server.requestCount)
        client.shutdown()
    }

    private fun ollamaResponse(): String = JSONObject().apply {
        put("message", JSONObject().apply {
            put("role", "assistant")
            put("content", "")
            put("tool_calls", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("function", JSONObject().apply {
                        put("name", "phone_action")
                        put("arguments", JSONObject().apply {
                            put("thought", "ok")
                            put("action_type", "ask_user")
                            put("question", "q")
                            put("completed", false)
                        })
                    })
                })
            })
        })
    }.toString()
}
