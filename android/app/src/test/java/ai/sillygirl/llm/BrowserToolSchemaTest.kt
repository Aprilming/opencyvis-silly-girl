package ai.sillygirl.llm

import ai.sillygirl.browser.BrowserAction
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserToolSchemaTest {

    private fun properties(): JSONObject = ToolSchema.phoneActionTool()
        .getJSONObject("function")
        .getJSONObject("parameters")
        .getJSONObject("properties")

    @Test
    fun mainSchemaExposesBrowserUseAction() {
        val enum = properties().getJSONObject("action_type").getJSONArray("enum")
        val actions = (0 until enum.length()).map { enum.getString(it) }.toSet()

        assertTrue("browser_use must be callable", actions.contains("browser_use"))
    }

    @Test
    fun browserActionEnumMatchesManagerActions() {
        val enum = properties().getJSONObject("browser_action").getJSONArray("enum")
        val values = (0 until enum.length()).map { enum.getString(it) }.toSet()

        assertEquals(BrowserAction.allValues.toSet(), values)
        assertTrue(values.contains("navigate"))
        assertTrue(values.contains("screenshot"))
        assertTrue(values.contains("click"))
        assertTrue(values.contains("get_text"))
        assertTrue(values.contains("find_elements"))
        assertTrue(values.contains("execute_js"))
    }

    @Test
    fun browserParametersHaveExpectedTypes() {
        val props = properties()

        assertEquals("string", props.getJSONObject("url").getString("type"))
        assertEquals("string", props.getJSONObject("selector").getString("type"))
        assertEquals("integer", props.getJSONObject("coordinate_x").getString("type"))
        assertEquals("integer", props.getJSONObject("coordinate_y").getString("type"))
        assertEquals("integer", props.getJSONObject("amount").getString("type"))
        assertEquals("string", props.getJSONObject("script").getString("type"))
        assertEquals("boolean", props.getJSONObject("full_page").getString("type"))
    }

    @Test
    fun userAgentEnumOffersDesktopAndMobile() {
        val enum = properties().getJSONObject("user_agent").getJSONArray("enum")
        val values = (0 until enum.length()).map { enum.getString(it) }.toSet()

        assertEquals(setOf("desktop", "mobile"), values)
    }

    @Test
    fun browserParametersAreDescribed() {
        val props = properties()
        for (name in listOf(
            "browser_action", "url", "selector", "coordinate_x", "coordinate_y",
            "amount", "script", "user_agent", "full_page"
        )) {
            val description = props.getJSONObject(name).getString("description")
            assertTrue("$name should have a description", description.isNotBlank())
            assertTrue("$name description should not be the raw key", description != name)
        }
    }
}
