package ai.sillygirl.browser

import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserJsTest {

    @Test
    fun clickTargetsSelectorThroughQuerySelector() {
        val script = BrowserJs.click("#submit")

        assertTrue(script.contains("querySelector(\"#submit\")"))
        assertTrue(script.contains("el.click()"))
        assertTrue(script.contains("JSON.stringify"))
    }

    @Test
    fun clickAtUsesCssPixelCoordinates() {
        val script = BrowserJs.clickAt(120, 240)

        assertTrue(script.contains("elementFromPoint(120, 240)"))
        assertTrue(script.contains("clientX: 120"))
    }

    @Test
    fun typeEscapesQuotesAndNewlines() {
        val script = BrowserJs.type("input[name='q']", "a\"b\nc")

        assertTrue(script.contains("querySelector(\"input[name='q']\")"))
        // JSONObject.quote produces a valid JS string literal: double quotes
        // are escaped and a newline becomes the two characters \n.
        assertTrue(script.contains("a\\\"b\\nc"))
        assertTrue(script.contains("dispatchEvent(new Event('input'"))
    }

    @Test
    fun scrollUsesNegativeDeltaForUp() {
        val up = BrowserJs.scroll("up", 500, null)
        val down = BrowserJs.scroll("down", 500, null)

        assertTrue(up.contains("var delta = -500;"))
        assertTrue(down.contains("var delta = 500;"))
        assertTrue(up.contains("window.scrollBy(0, delta)"))
    }

    @Test
    fun executeJsWrapsUserScriptInAsyncFunction() {
        val script = BrowserJs.executeJs("return document.title")

        assertTrue(script.contains("async function"))
        assertTrue(script.contains("return document.title"))
        assertTrue(script.contains("Script threw"))
    }

    @Test
    fun findElementsHasAnInteractiveElementDefault() {
        val script = BrowserJs.findElements(null)

        assertTrue(script.contains("a,button,input,textarea,select"))
        assertTrue(script.contains("CSS.escape"))
        assertTrue(script.contains("getBoundingClientRect"))
    }

    @Test
    fun waitingScriptPollsWithATimeout() {
        val script = BrowserJs.waitForDomStable(5_000)

        assertTrue(script.contains("setTimeout"))
        assertTrue(script.contains("5000"))
        assertTrue(script.contains("stable"))
    }
}
