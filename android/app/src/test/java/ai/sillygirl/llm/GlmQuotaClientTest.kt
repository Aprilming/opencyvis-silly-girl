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

class GlmQuotaClientTest {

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
    fun `official endpoint detection accepts both Zhipu hosts and paths`() {
        assertTrue(GlmQuotaClient.isOfficialEndpoint("https://open.bigmodel.cn/api/paas/v4"))
        assertTrue(GlmQuotaClient.isOfficialEndpoint("https://open.bigmodel.cn/api/coding/paas/v4"))
        assertTrue(GlmQuotaClient.isOfficialEndpoint("https://api.z.ai/api/paas/v4"))
        assertTrue(GlmQuotaClient.isOfficialEndpoint("https://API.Z.AI/api/coding/paas/v4"))
        assertTrue(GlmQuotaClient.isOfficialEndpoint("https://open.bigmodel.cn"))

        assertFalse(GlmQuotaClient.isOfficialEndpoint("https://proxy.example.com/api/paas/v4"))
        assertFalse(GlmQuotaClient.isOfficialEndpoint("https://open.bigmodel.cn.evil.test/api/paas/v4"))
        assertFalse(GlmQuotaClient.isOfficialEndpoint("https://api.deepseek.com/v1"))
        assertFalse(GlmQuotaClient.isOfficialEndpoint(""))
    }

    @Test
    fun `parse extracts Coding Plan limits with units and remaining percentage`() {
        val quota = GlmQuotaClient.parse(
            """
            {
              "code": 200,
              "success": true,
              "data": {
                "level": "lite",
                "limits": [
                  { "type": "CREDIT_LIMIT", "unit": 3, "number": 5, "usage": 2000, "currentValue": 71, "remaining": 1929, "percentage": 3, "nextResetTime": 1786073946574 },
                  { "type": "CREDIT_LIMIT", "unit": 6, "number": 1, "usage": 10000, "currentValue": 71, "remaining": 9929, "percentage": 1, "nextResetTime": 1786660486998 },
                  { "type": "TIME_LIMIT", "unit": 5, "number": 1, "usage": 0, "currentValue": 0, "remaining": 0, "percentage": 0, "nextResetTime": 1788000000000 },
                  { "type": "TOKENS_LIMIT", "unit": 5, "number": 1, "usage": 500000, "currentValue": 250000, "percentage": 50, "nextResetTime": 1789000000000 }
                ]
              }
            }
            """.trimIndent()
        )

        assertNotNull(quota)
        quota!!
        assertEquals("lite", quota.level)
        assertEquals(3, quota.limits.size)

        val fiveHour = quota.fiveHourLimit
        assertNotNull(fiveHour)
        assertEquals("CREDIT_LIMIT", fiveHour!!.type)
        assertEquals(5, fiveHour.number)
        assertEquals(2000L, fiveHour.usage)
        assertEquals(71L, fiveHour.currentValue)
        assertEquals(1929L, fiveHour.remaining)
        assertEquals(3, fiveHour.percentage)
        assertEquals(97, fiveHour.remainingPercentage)
        assertEquals(1786073946574L, fiveHour.nextResetTime)

        val weekly = quota.weeklyLimit
        assertNotNull(weekly)
        assertEquals(1, weekly!!.percentage)
        assertEquals(99, weekly.remainingPercentage)

        val monthly = quota.monthlyLimit
        assertNotNull(monthly)
        assertEquals("TOKENS_LIMIT", monthly!!.type)
        assertEquals(50, monthly.percentage)
        assertEquals(50, monthly.remainingPercentage)
        assertEquals(250000L, monthly.remaining)

        assertEquals(97, quota.remainingPercentage)
    }

    @Test
    fun `parse clamps percentage and handles missing fields`() {
        val quota = GlmQuotaClient.parse(
            """
            {
              "code": 200,
              "data": {
                "level": "pro",
                "limits": [
                  { "type": "CREDIT_LIMIT", "unit": 3, "usage": 1000, "currentValue": 400 },
                  { "type": "CREDIT_LIMIT", "unit": 6, "percentage": 150 }
                ]
              }
            }
            """.trimIndent()
        )

        assertNotNull(quota)
        quota!!
        assertEquals("pro", quota.level)
        val fiveHour = quota.fiveHourLimit!!
        assertEquals(40, fiveHour.percentage)
        assertEquals(60, fiveHour.remainingPercentage)
        assertEquals(600L, fiveHour.remaining)
        assertEquals(0L, fiveHour.nextResetTime)
        val weekly = quota.weeklyLimit!!
        assertEquals(100, weekly.percentage)
        assertEquals(0, weekly.remainingPercentage)
    }

    @Test
    fun `parse returns null for malformed error or planless payloads`() {
        assertNull(GlmQuotaClient.parse(""))
        assertNull(GlmQuotaClient.parse("{broken"))
        assertNull(GlmQuotaClient.parse("""{"code":500,"success":false,"data":null}"""))
        assertNull(GlmQuotaClient.parse("""{"code":200,"success":false,"data":{"level":"lite","limits":[]}}"""))
        assertNull(GlmQuotaClient.parse("""{"code":200,"success":true,"data":{"level":"lite","limits":[]}}"""))
        assertNull(
            GlmQuotaClient.parse(
                """{"code":200,"success":true,"data":{"level":"lite","limits":[{"type":"OTHER","unit":3}]}}"""
            )
        )
    }

    @Test
    fun `fetch hits quota route with raw key and caches result`() = runTest {
        val body = """{"code":200,"success":true,"data":{"level":"lite","limits":[{"type":"CREDIT_LIMIT","unit":3,"number":5,"usage":2000,"currentValue":71,"remaining":1929,"percentage":3,"nextResetTime":1786073946574}]}}"""
        server.enqueue(MockResponse().setBody(body))
        server.enqueue(MockResponse().setBody(body))

        val baseUrl = server.url("/api/coding/paas/v4").toString()
        val first = GlmQuotaClient.fetch("sk-glm-raw", baseUrl, force = true)
        assertEquals("lite", first?.level)
        assertEquals(97, first?.remainingPercentage)

        val request = server.takeRequest()
        assertEquals("/api/monitor/usage/quota/limit", request.path)
        assertEquals("sk-glm-raw", request.getHeader("Authorization"))

        // Second call within the TTL is served from memory.
        val cached = GlmQuotaClient.fetch("sk-glm-raw", baseUrl)
        assertEquals(97, cached?.remainingPercentage)
        assertEquals(1, server.requestCount)

        // force=true bypasses the cache.
        val refreshed = GlmQuotaClient.fetch("sk-glm-raw", baseUrl, force = true)
        assertEquals(97, refreshed?.remainingPercentage)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `fetch retries once with Bearer auth after 401`() = runTest {
        val body = """{"code":200,"success":true,"data":{"level":"max","limits":[{"type":"CREDIT_LIMIT","unit":3,"percentage":10}]}}"""
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        server.enqueue(MockResponse().setBody(body))

        val quota = GlmQuotaClient.fetch(
            apiKey = "sk-glm-retry",
            baseUrl = server.url("/api/paas/v4").toString(),
            force = true,
        )

        assertEquals("max", quota?.level)
        assertEquals(90, quota?.remainingPercentage)
        assertEquals(2, server.requestCount)
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("sk-glm-retry", first.getHeader("Authorization"))
        assertEquals("Bearer sk-glm-retry", second.getHeader("Authorization"))
        assertEquals("/api/monitor/usage/quota/limit", first.path)
        assertEquals("/api/monitor/usage/quota/limit", second.path)
    }

    @Test
    fun `fetch returns null for forbidden non-200 and malformed responses`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(403))
        assertNull(
            GlmQuotaClient.fetch(
                "sk-glm-403",
                server.url("/api/paas/v4").toString(),
                force = true,
            )
        )
        assertEquals(2, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(500).setBody("oops"))
        assertNull(
            GlmQuotaClient.fetch(
                "sk-glm-500",
                server.url("/api/paas/v4").toString(),
                force = true,
            )
        )

        server.enqueue(MockResponse().setBody("not json"))
        assertNull(
            GlmQuotaClient.fetch(
                "sk-glm-bad",
                server.url("/api/paas/v4").toString(),
                force = true,
            )
        )
    }

    @Test
    fun `fetch returns null for blank key without touching the network`() = runTest {
        assertNull(
            GlmQuotaClient.fetch(
                apiKey = "",
                baseUrl = server.url("/api/paas/v4").toString(),
                force = true,
            )
        )
        assertEquals(0, server.requestCount)
    }
}
