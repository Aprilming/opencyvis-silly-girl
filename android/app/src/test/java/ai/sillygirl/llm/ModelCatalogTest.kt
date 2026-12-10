package ai.sillygirl.llm

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ModelCatalogTest {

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

    @Test
    fun openAiCompatible_usesV1ModelsAndParsesData() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"gpt-b"},{"id":"gpt-a"}]}"""))

        val models = ModelCatalog.fetch(
            provider = "openai",
            baseUrl = server.url("/v1").toString(),
            apiKey = "sk-test"
        )

        assertEquals(listOf("gpt-a", "gpt-b"), models)
        val request = server.takeRequest()
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer sk-test", request.getHeader("Authorization"))
    }

    @Test
    fun openAiCompatible_fallsBackToV1WhenRootReturns404() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"my-model"}]}"""))

        val models = ModelCatalog.fetch(
            provider = "openai",
            baseUrl = server.url("/").toString(),
            apiKey = ""
        )

        assertEquals(listOf("my-model"), models)
        assertEquals("/models", server.takeRequest().path)
        assertEquals("/v1/models", server.takeRequest().path)
    }

    @Test
    fun ollama_parsesTagNames() = runTest {
        server.enqueue(MockResponse().setBody(
            """{"models":[{"name":"qwen3:8b"},{"name":"llama3:latest"}]}"""
        ))

        val models = ModelCatalog.fetch(
            provider = "ollama",
            baseUrl = server.url("/").toString(),
            apiKey = ""
        )

        assertEquals(listOf("llama3:latest", "qwen3:8b"), models)
        assertEquals("/api/tags", server.takeRequest().path)
    }

    @Test
    fun anthropic_usesModelListEndpointAndHeaders() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"claude-sonnet-4-7"}]}"""))

        val models = ModelCatalog.fetch(
            provider = "anthropic",
            baseUrl = server.url("/").toString(),
            apiKey = "sk-ant"
        )

        assertEquals(listOf("claude-sonnet-4-7"), models)
        val request = server.takeRequest()
        assertEquals("/v1/models?limit=1000", request.path)
        assertEquals("sk-ant", request.getHeader("x-api-key"))
        assertEquals("2023-06-01", request.getHeader("anthropic-version"))
    }
}
