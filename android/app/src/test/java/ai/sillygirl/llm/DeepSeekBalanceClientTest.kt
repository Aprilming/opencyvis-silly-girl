package ai.sillygirl.llm

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DeepSeekBalanceClientTest {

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
    fun `official endpoint detection ignores paths and proxies`() {
        assertTrue(DeepSeekBalanceClient.isOfficialEndpoint("https://api.deepseek.com"))
        assertTrue(DeepSeekBalanceClient.isOfficialEndpoint("https://api.deepseek.com/v1"))
        assertTrue(DeepSeekBalanceClient.isOfficialEndpoint("https://API.DEEPSEEK.COM/beta"))

        assertFalse(DeepSeekBalanceClient.isOfficialEndpoint("https://proxy.example.com/v1"))
        assertFalse(DeepSeekBalanceClient.isOfficialEndpoint("https://api.deepseek.com.evil.test/v1"))
        assertFalse(DeepSeekBalanceClient.isOfficialEndpoint(""))
    }

    @Test
    fun `parse prefers CNY when multiple currencies are returned`() {
        val balance = DeepSeekBalanceClient.parse(
            """
            {
              "is_available": true,
              "balance_infos": [
                {"currency": "USD", "total_balance": "5.00"},
                {"currency": "CNY", "total_balance": "110.00"}
              ]
            }
            """.trimIndent()
        )

        assertNotNull(balance)
        assertEquals("CNY", balance!!.currency)
        assertEquals("110.00", balance.total)
        assertEquals("¥110.00", balance.display())
    }

    @Test
    fun `parse returns null for malformed or empty payloads`() {
        assertNull(DeepSeekBalanceClient.parse(""))
        assertNull(DeepSeekBalanceClient.parse("{broken"))
        assertNull(DeepSeekBalanceClient.parse("""{"is_available":false}"""))
        assertNull(DeepSeekBalanceClient.parse("""{"balance_infos":[]}"""))
    }

    @Test
    fun `display uses the right symbol per currency`() {
        assertEquals("\$12.34", DeepSeekBalance("USD", "12.34").display())
        assertEquals("12.34 EUR", DeepSeekBalance("EUR", "12.34").display())
    }

    @Test
    fun `fetch calls user balance and sends bearer token`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"8.88"}]}"""
            )
        )

        val balance = DeepSeekBalanceClient.fetch(
            apiKey = "sk-deepseek",
            baseUrl = server.url("/v1").toString(),
            force = true,
        )

        assertEquals("¥8.88", balance?.display())
        val request = server.takeRequest()
        assertEquals("/user/balance", request.path)
        assertEquals("Bearer sk-deepseek", request.getHeader("Authorization"))
    }

    @Test
    fun `fetch returns null for blank key without touching the network`() = runTest {
        assertNull(
            DeepSeekBalanceClient.fetch(
                apiKey = "",
                baseUrl = server.url("/v1").toString(),
                force = true,
            )
        )
        assertEquals(0, server.requestCount)
    }
}
