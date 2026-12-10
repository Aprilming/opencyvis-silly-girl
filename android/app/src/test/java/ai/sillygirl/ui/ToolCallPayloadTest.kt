package ai.sillygirl.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallPayloadTest {

    @Test
    fun `encode and decode round-trip every field`() {
        val encoded = ToolCallPayload.encode(
            actionType = "shell",
            detail = "Shell: ls -la\nfile1",
            success = false,
            durationMs = 1234L
        )
        val decoded = ToolCallPayload.decode(encoded)
        assertEquals("shell", decoded?.actionType)
        assertEquals("Shell: ls -la\nfile1", decoded?.detail)
        assertFalse(decoded?.success ?: true)
        assertEquals(1234L, decoded?.durationMs)
    }

    @Test
    fun `decode returns null for legacy plain text`() {
        assertNull(ToolCallPayload.decode("Tapped at (1, 2)"))
    }

    @Test
    fun `detail trims engine prefixes and display suffixes`() {
        assertEquals(
            "新浪财经",
            ToolCallUi.detail(
                ToolCallPayload(
                    "open_app",
                    "Opened 新浪财经 (com.sina.finance) on display 68",
                    true,
                    2000L
                )
            )
        )
        assertEquals(
            "date +%H:%M",
            ToolCallUi.detail(
                ToolCallPayload("shell", "Shell: date +%H:%M\n09:12", true, 10L)
            )
        )
    }

    @Test
    fun `detail keeps tap coordinates only`() {
        assertEquals(
            "(540, 1200)",
            ToolCallUi.detail(ToolCallPayload("tap", "Tapped at (540, 1200)", true, 420L))
        )
    }

    @Test
    fun `duration uses compact seconds and minutes`() {
        assertEquals("0.4s", ToolCallUi.duration(420L))
        assertEquals("8s", ToolCallUi.duration(8_000L))
        assertEquals("1m 5s", ToolCallUi.duration(65_000L))
    }

    @Test
    fun `failed rows keep their success flag`() {
        val decoded = ToolCallPayload.decode(
            ToolCallPayload.encode("browser_use", "blocked", false, 500L)
        )
        assertTrue(decoded != null && !decoded.success)
    }
}
