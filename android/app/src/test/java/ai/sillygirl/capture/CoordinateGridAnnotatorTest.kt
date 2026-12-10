package ai.sillygirl.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoordinateGridAnnotatorTest {

    @Test
    fun `computeGridSpec scales cleanly across resolutions`() {
        assertEquals(
            CoordinateGridAnnotator.GridSpec(minorStep = 50, majorStep = 100),
            CoordinateGridAnnotator.computeGridSpec(480, 800)
        )
        assertEquals(
            CoordinateGridAnnotator.GridSpec(minorStep = 100, majorStep = 200),
            CoordinateGridAnnotator.computeGridSpec(720, 1600)
        )
        assertEquals(
            CoordinateGridAnnotator.GridSpec(minorStep = 100, majorStep = 200),
            CoordinateGridAnnotator.computeGridSpec(1080, 2400)
        )
        assertEquals(
            CoordinateGridAnnotator.GridSpec(minorStep = 150, majorStep = 300),
            CoordinateGridAnnotator.computeGridSpec(1440, 3200)
        )
    }

    @Test
    fun `annotateBase64 returns null for invalid dimensions`() {
        assertNull(CoordinateGridAnnotator.annotateBase64("AAAA", 0, 2400))
        assertNull(CoordinateGridAnnotator.annotateBase64("AAAA", 1080, -1))
    }
}
