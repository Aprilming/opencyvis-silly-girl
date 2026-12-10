package ai.sillygirl.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DebugLogBufferTest {

    @Before
    fun setUp() {
        DebugLogBuffer.clear()
    }

    @Test
    fun `records and formats log entries in order`() {
        DebugLogBuffer.record("I", "AgentEngine", "Step 1 TIMING: action=42ms total=1200ms", 1_700_000_000_000L)
        DebugLogBuffer.record("W", "InputInjector", "Input injection rejected", 1_700_000_001_000L)

        assertEquals(2, DebugLogBuffer.size())
        val formatted = DebugLogBuffer.formatText()
        assertTrue(formatted.contains("I/AgentEngine: Step 1 TIMING: action=42ms total=1200ms"))
        assertTrue(formatted.contains("W/InputInjector: Input injection rejected"))
    }

    @Test
    fun `ring buffer evicts oldest entries beyond capacity`() {
        for (i in 1..600) {
            DebugLogBuffer.record("I", "Test", "msg-$i", i.toLong())
        }
        assertEquals(500, DebugLogBuffer.size())
        val snap = DebugLogBuffer.snapshot()
        assertEquals("msg-101", snap.first().message)
        assertEquals("msg-600", snap.last().message)
    }

    @Test
    fun `clear resets buffer`() {
        DebugLogBuffer.i("AgentEngine", "hello")
        assertEquals(1, DebugLogBuffer.size())
        DebugLogBuffer.clear()
        assertEquals(0, DebugLogBuffer.size())
        assertEquals("", DebugLogBuffer.formatText())
    }
}
