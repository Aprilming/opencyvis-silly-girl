package ai.sillygirl.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SlashCommandsTest {

    @Test
    fun `command without arguments`() {
        val invocation = SlashCommands.parse("/weather")
        assertNotNull(invocation)
        assertEquals("weather", invocation!!.token)
        assertEquals("", invocation.rest)
    }

    @Test
    fun `command with task body`() {
        val invocation = SlashCommands.parse("/weather 北京 明天")
        assertNotNull(invocation)
        assertEquals("weather", invocation!!.token)
        assertEquals("北京 明天", invocation.rest)
    }

    @Test
    fun `newlines and surrounding spaces are trimmed`() {
        val invocation = SlashCommands.parse("  /skill-name\n  do the thing  ")
        assertNotNull(invocation)
        assertEquals("skill-name", invocation!!.token)
        assertEquals("do the thing", invocation.rest)
    }

    @Test
    fun `full width slash is accepted`() {
        val invocation = SlashCommands.parse("／天气 查询")
        assertNotNull(invocation)
        assertEquals("天气", invocation!!.token)
        assertEquals("查询", invocation.rest)
    }

    @Test
    fun `plain text is not an invocation`() {
        assertNull(SlashCommands.parse("打开天气"))
        assertNull(SlashCommands.parse("/"))
        assertNull(SlashCommands.parse("  "))
    }
}
