package ai.sillygirl.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies sprite grid invariants for [HomePixelPetsView] so out-of-bounds
 * indexing cannot occur when drawing the pixel crab, whale, or rainbow spray.
 */
class HomePixelPetsSpriteTest {

    @Test
    fun `crab sprite rows match CRAB_W`() {
        assertEquals(HomePixelPetsView.CRAB_H - 1, HomePixelPetsView.CRAB_BODY.size)
        for (row in HomePixelPetsView.CRAB_BODY) {
            assertEquals(HomePixelPetsView.CRAB_W, row.length)
        }
        assertEquals(HomePixelPetsView.CRAB_W, HomePixelPetsView.CRAB_LEGS_A.length)
        assertEquals(HomePixelPetsView.CRAB_W, HomePixelPetsView.CRAB_LEGS_B.length)
    }

    @Test
    fun `whale sprite frames match WHALE_W and WHALE_H`() {
        assertEquals(HomePixelPetsView.WHALE_H, HomePixelPetsView.WHALE_FRAME_A.size)
        assertEquals(HomePixelPetsView.WHALE_H, HomePixelPetsView.WHALE_FRAME_B.size)
        for (row in HomePixelPetsView.WHALE_FRAME_A) {
            assertEquals(HomePixelPetsView.WHALE_W, row.length)
        }
        for (row in HomePixelPetsView.WHALE_FRAME_B) {
            assertEquals(HomePixelPetsView.WHALE_W, row.length)
        }
        assertTrue(HomePixelPetsView.WHALE_BLOWHOLE_COL in 0 until HomePixelPetsView.WHALE_W)
        assertTrue(HomePixelPetsView.WHALE_W > HomePixelPetsView.CRAB_W)
    }

    @Test
    fun `rainbow spray has 7 valid bands above whale back`() {
        assertEquals(7, HomePixelPetsView.RAINBOW_BAND_ARCS.size)
        for (band in HomePixelPetsView.RAINBOW_BAND_ARCS) {
            assertTrue(band.isNotEmpty())
            for ((dx, dy) in band) {
                assertTrue("dx must be positive: $dx", dx > 0)
                assertTrue("dy must stay within sky headroom: $dy", dy in 1..HomePixelPetsView.WHALE_BASE_ROW)
            }
        }
    }
}
