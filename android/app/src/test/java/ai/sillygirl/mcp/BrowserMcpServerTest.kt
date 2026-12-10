package ai.sillygirl.mcp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import ai.sillygirl.browser.WebViewBrowser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserMcpServerTest {

    private lateinit var context: Context
    private lateinit var browser: WebViewBrowser
    private lateinit var server: BrowserMcpServer
    private lateinit var store: McpServerStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        browser = WebViewBrowser(context)
        server = BrowserMcpServer(browser)
        store = McpServerStore(context)
    }

    @After
    fun tearDown() {
        server.stop()
        browser.destroy()
    }

    @Test
    fun mcpServerStartsAndAnswersInitializeAndToolsList() = runBlocking {
        assertTrue(server.start())
        assertTrue(server.isRunning)
        assertTrue(server.port > 0)

        store.syncBuiltinBrowser(server.endpointUrl(), server.authToken, server.toolNames())
        val cfg = store.getServer(McpServerStore.BUILTIN_BROWSER_NAME)!!
        val result = store.testHttpConnection(cfg)
        assertTrue(result.isSuccess)
        val tools = result.getOrThrow()
        assertTrue(tools.contains("browser_navigate"))
        assertTrue(tools.contains("browser_screenshot"))
        assertTrue(tools.contains("browser_download"))
        assertEquals(server.toolNames(), tools)
    }

    @Test
    fun storeCrudAndBuiltinProtection() {
        store.syncBuiltinBrowser("http://127.0.0.1:12345/mcp", "tok", listOf("browser_navigate"))
        assertFalse(store.deleteServer(McpServerStore.BUILTIN_BROWSER_NAME))

        store.upsertServer(
            McpServerStore.ServerConfig(
                name = "custom-http",
                url = "https://example.com/mcp",
                note = "test"
            )
        )
        assertEquals("https://example.com/mcp", store.getServer("custom-http")?.url)
        assertTrue(store.setEnabled("custom-http", false))
        assertFalse(store.getServer("custom-http")!!.enabled)
        assertTrue(store.deleteServer("custom-http"))
    }
}
