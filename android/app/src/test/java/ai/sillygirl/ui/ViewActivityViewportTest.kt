package ai.sillygirl.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewActivityViewportTest {

    @Test
    fun `computeFitViewportSize scales 1080x1920 into 720x720 without cropping`() {
        assertEquals(
            405 to 720,
            ViewActivity.computeFitViewportSize(
                containerWidth = 720,
                containerHeight = 720,
                vdWidth = 1080,
                vdHeight = 1920,
            )
        )
    }

    @Test
    fun `computeFitViewportSize fits portrait VD inside taller phone screen`() {
        assertEquals(
            1080 to 1920,
            ViewActivity.computeFitViewportSize(
                containerWidth = 1080,
                containerHeight = 2400,
                vdWidth = 1080,
                vdHeight = 1920,
            )
        )
    }

    @Test
    fun `computeFitViewportSize handles zero dimensions safely`() {
        assertEquals(
            720 to 720,
            ViewActivity.computeFitViewportSize(
                containerWidth = 720,
                containerHeight = 720,
                vdWidth = 0,
                vdHeight = 1920,
            )
        )
    }
}
