package ai.sillygirl.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VirtualDisplaySizeTest {

    private val physicalWidth = 1080
    private val physicalHeight = 2400
    private val physicalDpi = 420

    private fun resolve(mode: String, width: Int = 0, height: Int = 0) =
        VirtualDisplaySize.resolve(
            mode = mode,
            customWidth = width,
            customHeight = height,
            physicalWidth = physicalWidth,
            physicalHeight = physicalHeight,
            physicalDpi = physicalDpi,
        )

    @Test
    fun `device mode follows the physical screen`() {
        val spec = resolve(VirtualDisplaySize.MODE_DEVICE)
        assertEquals(physicalWidth, spec.width)
        assertEquals(physicalHeight, spec.height)
        assertEquals(physicalDpi, spec.dpi)
    }

    @Test
    fun `portrait preset keeps the physical logical width`() {
        val spec = resolve("1080x1920")
        assertEquals(1080, spec.width)
        assertEquals(1920, spec.height)
        // Same pixel width as the physical screen -> same density.
        assertEquals(physicalDpi, spec.dpi)
    }

    @Test
    fun `landscape preset keeps its dimensions`() {
        val spec = resolve("1920x1080")
        assertEquals(1920, spec.width)
        assertEquals(1080, spec.height)
        // Landscape targets reference the physical long side (2400):
        // 420 * 1920 / 2400 = 336.
        assertEquals(336, spec.dpi)
    }

    @Test
    fun `density does not depend on the current physical rotation`() {
        val portraitPhone = VirtualDisplaySize.resolve(
            mode = "1080x1920",
            customWidth = 0,
            customHeight = 0,
            physicalWidth = 1080,
            physicalHeight = 2400,
            physicalDpi = 420,
        )
        val landscapePhone = VirtualDisplaySize.resolve(
            mode = "1080x1920",
            customWidth = 0,
            customHeight = 0,
            physicalWidth = 2400,
            physicalHeight = 1080,
            physicalDpi = 420,
        )
        assertEquals(portraitPhone.dpi, landscapePhone.dpi)
    }

    @Test
    fun `custom dimensions are used as-is`() {
        val spec = resolve(VirtualDisplaySize.MODE_CUSTOM, width = 720, height = 1280)
        assertEquals(720, spec.width)
        assertEquals(1280, spec.height)
        // 420 * 720 / 1080 = 280
        assertEquals(280, spec.dpi)
    }

    @Test
    fun `square physical screen keeps logical width for a tall custom display`() {
        val spec = VirtualDisplaySize.resolve(
            mode = VirtualDisplaySize.MODE_CUSTOM,
            customWidth = 1080,
            customHeight = 1920,
            physicalWidth = 720,
            physicalHeight = 720,
            physicalDpi = 320,
        )
        assertEquals(1080, spec.width)
        assertEquals(1920, spec.height)
        // 320 * 1080 / 720 = 480 dpi -> 360dp logical width, matching the
        // 720px @ 320dpi physical screen.
        assertEquals(480, spec.dpi)
        assertEquals(360, spec.width * 160 / spec.dpi)
    }

    @Test
    fun `invalid custom dimensions fall back to the physical screen`() {
        val tooSmall = resolve(VirtualDisplaySize.MODE_CUSTOM, width = 100, height = 100)
        assertEquals(physicalWidth, tooSmall.width)
        assertEquals(physicalDpi, tooSmall.dpi)

        val tooManyPixels = resolve(VirtualDisplaySize.MODE_CUSTOM, width = 2560, height = 2560)
        assertEquals(physicalWidth, tooManyPixels.width)
        assertEquals(physicalDpi, tooManyPixels.dpi)
    }

    @Test
    fun `unknown preset falls back to the physical screen`() {
        val spec = resolve("not-a-preset")
        assertEquals(physicalWidth, spec.width)
        assertEquals(physicalHeight, spec.height)
        assertEquals(physicalDpi, spec.dpi)
    }

    @Test
    fun `preset parser accepts width-by-height only`() {
        assertEquals(1080 to 1920, VirtualDisplaySize.parsePreset("1080x1920"))
        assertEquals(1080 to 2000, VirtualDisplaySize.parsePreset("1080x2000"))
        assertNull(VirtualDisplaySize.parsePreset("bogus"))
        assertNull(VirtualDisplaySize.parsePreset("100x100"))
        assertNull(VirtualDisplaySize.parsePreset("2560x2560"))
    }
}
