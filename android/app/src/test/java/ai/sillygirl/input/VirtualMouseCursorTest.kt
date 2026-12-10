package ai.sillygirl.input

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VirtualMouseCursorTest {

    @Before
    fun setUp() = VirtualMouseCursor.reset()

    @After
    fun tearDown() = VirtualMouseCursor.reset()

    @Test
    fun `moveTo makes the cursor visible and clamps to display bounds`() {
        VirtualMouseCursor.moveTo(
            displayId = 7,
            x = 2_000,
            y = -30,
            displayWidth = 540,
            displayHeight = 1170,
            action = "tap",
        )

        val state = VirtualMouseCursor.state.value
        assertTrue(state.visible)
        assertEquals(7, state.displayId)
        assertEquals(539, state.x)
        assertEquals(0, state.y)
        assertEquals(540, state.displayWidth)
        assertEquals(1170, state.displayHeight)
        assertEquals("tap", state.lastAction)
    }

    @Test
    fun `hide keeps the last position but stops rendering`() {
        VirtualMouseCursor.moveTo(3, 100, 200, 540, 1170, "swipe")
        VirtualMouseCursor.hide()

        val state = VirtualMouseCursor.state.value
        assertFalse(state.visible)
        assertEquals(100, state.x)
        assertEquals(200, state.y)
    }

    @Test
    fun `reset clears the cursor state`() {
        VirtualMouseCursor.moveTo(3, 100, 200, 540, 1170, "tap")
        VirtualMouseCursor.reset()

        val state = VirtualMouseCursor.state.value
        assertFalse(state.visible)
        assertEquals(-1, state.displayId)
        assertEquals(0, state.x)
        assertEquals(0, state.y)
    }

    @Test
    fun `invalid display size is ignored`() {
        VirtualMouseCursor.moveTo(3, 100, 200, 0, 0, "tap")
        assertFalse(VirtualMouseCursor.state.value.visible)
    }

    @Test
    fun `cursor size stays within readable pixel bounds`() {
        assertEquals(22f, VirtualMouseCursor.cursorSize(200, 300), 0.01f)
        assertEquals(32.4f, VirtualMouseCursor.cursorSize(540, 1170), 0.01f)
        assertEquals(80f, VirtualMouseCursor.cursorSize(4000, 4000), 0.01f)
    }
}
