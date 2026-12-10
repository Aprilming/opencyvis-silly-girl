package ai.sillygirl.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserActionInputTest {

    @Test
    fun parsesNavigateWithBrowserAction() {
        val input = BrowserActionInput.fromMap(
            mapOf(
                "browser_action" to "navigate",
                "url" to "https://example.com",
                "full_page" to false
            )
        )

        assertEquals(BrowserAction.NAVIGATE, input?.action)
        assertEquals("https://example.com", input?.url)
    }

    @Test
    fun acceptsOpenMinisStyleActionKey() {
        val input = BrowserActionInput.fromMap(
            mapOf("action" to "screenshot", "full_page" to true)
        )

        assertEquals(BrowserAction.SCREENSHOT, input?.action)
        assertEquals(true, input?.fullPage)
    }

    @Test
    fun parsesClickSelectorAndCoordinates() {
        val bySelector = BrowserActionInput.fromMap(
            mapOf("browser_action" to "click", "selector" to "#submit")
        )
        assertEquals("#submit", bySelector?.selector)

        val byCoordinates = BrowserActionInput.fromMap(
            mapOf(
                "browser_action" to "click",
                "coordinate_x" to 120,
                "coordinate_y" to 240
            )
        )
        assertEquals(120, byCoordinates?.coordinateX)
        assertEquals(240, byCoordinates?.coordinateY)

        // Legacy x/y aliases are accepted too.
        val byAlias = BrowserActionInput.fromMap(
            mapOf("browser_action" to "click", "x" to 10, "y" to 20)
        )
        assertEquals(10, byAlias?.coordinateX)
        assertEquals(20, byAlias?.coordinateY)
    }

    @Test
    fun parsesScrollAndJsParameters() {
        val scroll = BrowserActionInput.fromMap(
            mapOf(
                "browser_action" to "scroll",
                "direction" to "up",
                "amount" to 900,
                "selector" to "div.feed"
            )
        )
        assertEquals("up", scroll?.direction)
        assertEquals(900, scroll?.amount)
        assertEquals("div.feed", scroll?.selector)

        val js = BrowserActionInput.fromMap(
            mapOf("browser_action" to "execute_js", "script" to "return document.title")
        )
        assertEquals("return document.title", js?.script)
    }

    @Test
    fun parsesWaitAndUserAgent() {
        val wait = BrowserActionInput.fromMap(
            mapOf("browser_action" to "wait_for_dom_stable", "timeout_seconds" to 12)
        )
        assertEquals(12, wait?.timeoutSeconds)

        val ua = BrowserActionInput.fromMap(
            mapOf("browser_action" to "set_user_agent", "user_agent" to "desktop")
        )
        assertEquals("desktop", ua?.userAgent)
    }

    @Test
    fun rejectsMissingOrUnknownAction() {
        assertNull(BrowserActionInput.fromMap(emptyMap()))
        assertNull(BrowserActionInput.fromMap(mapOf("browser_action" to "teleport")))
    }

    @Test
    fun everyActionHasAStableStringValue() {
        for (action in BrowserAction.entries) {
            assertEquals(action, BrowserAction.fromString(action.value))
            assertTrue(BrowserAction.allValues.contains(action.value))
            assertFalse(action.value.isBlank())
        }
        assertNull(BrowserAction.fromString("not-an-action"))
    }
}
