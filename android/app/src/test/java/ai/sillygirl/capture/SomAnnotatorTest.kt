package ai.sillygirl.capture

import ai.sillygirl.accessibility.UiBounds
import ai.sillygirl.accessibility.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SomAnnotatorTest {

    @Test
    fun `selectMarkableElements prioritizes interactive controls and filters containers and tiny nodes`() {
        val elements = listOf(
            // Full-screen container -> should be skipped
            UiElement(1, "FrameLayout", null, null, listOf("clickable"), UiBounds(0, 0, 1080, 2400), 0),
            // Tiny separator -> should be skipped
            UiElement(2, "View", null, null, listOf("clickable"), UiBounds(0, 100, 1080, 102), 1),
            // Primary clickable button
            UiElement(3, "Button", "发送", null, listOf("clickable"), UiBounds(800, 2000, 1040, 2120), 2),
            // Overlapping duplicate child inside the same button (>70% IoU) -> should be deduplicated
            UiElement(4, "TextView", "发送", null, emptyList(), UiBounds(810, 2010, 1030, 2110), 3),
            // Separate labeled text element -> should be kept in pass 2
            UiElement(5, "TextView", "标题", null, emptyList(), UiBounds(40, 120, 400, 200), 2),
        )

        val selected = SomAnnotator.selectMarkableElements(elements, 1080, 2400)
        assertEquals(listOf(3, 5), selected.map { it.id })
        assertEquals(920, selected[0].centerX)
        assertEquals(2060, selected[0].centerY)
    }

    @Test
    fun `selectMarkableElements respects maxMarks cap`() {
        val elements = (1..80).map { i ->
            val top = i * 25
            UiElement(i, "Button", "Item $i", null, listOf("clickable"), UiBounds(10, top, 500, top + 20), 1)
        }
        val selected = SomAnnotator.selectMarkableElements(elements, 1080, 2400, maxMarks = 15)
        assertEquals(15, selected.size)
        assertTrue(selected.all { it.id <= 15 })
    }
}
