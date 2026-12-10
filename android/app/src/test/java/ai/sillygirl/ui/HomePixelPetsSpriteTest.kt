package ai.sillygirl.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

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

    @Test
    fun `tapping crab makes it flee away at boosted speed`() {
        val state = HomePixelPetsView.PetPlaygroundState()
        val sceneCols = 60
        state.onStageResized(sceneCols)
        state.crabX = 20f
        state.crabDir = -1

        // Tap left half of crab -> flees right
        val target = state.onTap(22f, HomePixelPetsView.CRAB_BASE_ROW + 3f, sceneCols)
        assertEquals(HomePixelPetsView.TapTarget.CRAB, target)
        assertEquals(1, state.crabDir)
        assertEquals(HomePixelPetsView.CRAB_FLEE_TICKS, state.crabFleeTicks)
        assertEquals(HomePixelPetsView.ALERT_SHOW_TICKS, state.crabAlertTicks)

        val beforeX = state.crabX
        val beforeY = state.crabY
        state.advanceFrame(sceneCols)
        assertEquals(beforeX + HomePixelPetsView.CRAB_FLEE_SPEED, state.crabX, 0.01f)
        assertTrue("crab should also move vertically on the beach", state.crabY != beforeY)

        // Tap right half of crab -> flees left
        val target2 = state.onTap(state.crabX + HomePixelPetsView.CRAB_W - 1f, state.crabY + 3f, sceneCols)
        assertEquals(HomePixelPetsView.TapTarget.CRAB, target2)
        assertEquals(-1, state.crabDir)

        // After fleeing, crab vanishes and then reappears
        repeat(HomePixelPetsView.CRAB_FLEE_TICKS) { state.advanceFrame(sceneCols) }
        assertFalse(state.crabVisible)
        repeat(HomePixelPetsView.CRAB_RESPAWN_TICKS) { state.advanceFrame(sceneCols) }
        assertTrue(state.crabVisible)
    }

    @Test
    fun `tapping whale makes it flee away and spray rainbow`() {
        val state = HomePixelPetsView.PetPlaygroundState(Random(7))
        val sceneCols = 60
        state.onStageResized(sceneCols)
        state.whaleX = 18f
        state.whaleDir = 1

        // Tap right half of whale -> flees left + sprays rainbow
        val target = state.onTap(18f + HomePixelPetsView.WHALE_W - 2f, HomePixelPetsView.WHALE_BASE_ROW + 5f, sceneCols)
        assertEquals(HomePixelPetsView.TapTarget.WHALE, target)
        assertEquals(-1, state.whaleDir)
        assertEquals(HomePixelPetsView.WHALE_FLEE_TICKS, state.whaleFleeTicks)
        assertTrue(state.isSprayingRainbow)

        val beforeX = state.whaleX
        state.advanceFrame(sceneCols)
        assertEquals(beforeX - HomePixelPetsView.WHALE_FLEE_SPEED, state.whaleX, 0.01f)

        // After fleeing, whale dives/vanishes and then reappears
        repeat(HomePixelPetsView.WHALE_FLEE_TICKS) { state.advanceFrame(sceneCols) }
        assertFalse(state.whaleVisible)
        repeat(HomePixelPetsView.WHALE_RESPAWN_TICKS) { state.advanceFrame(sceneCols) }
        assertTrue(state.whaleVisible)
    }

    @Test
    fun `whale spray cycles through rainbow, hearts, stars, and confetti`() {
        val state = HomePixelPetsView.PetPlaygroundState()
        val seen = mutableListOf<HomePixelPetsView.SprayEffect>()
        repeat(4) {
            state.triggerRainbowSpray()
            assertTrue(state.isSprayingRainbow)
            seen.add(state.currentSprayEffect)
        }
        assertEquals(
            listOf(
                HomePixelPetsView.SprayEffect.RAINBOW,
                HomePixelPetsView.SprayEffect.HEARTS,
                HomePixelPetsView.SprayEffect.STARS,
                HomePixelPetsView.SprayEffect.CONFETTI
            ),
            seen
        )
    }

    @Test
    fun `multiple gemini stars stay stationary while twinkling and respawn in sky on tap`() {
        assertEquals(HomePixelPetsView.GEMINI_H, HomePixelPetsView.GEMINI_STAR.size)
        for (row in HomePixelPetsView.GEMINI_STAR) {
            assertEquals(HomePixelPetsView.GEMINI_W, row.length)
        }
        assertEquals(HomePixelPetsView.GEMINI_MINI_H, HomePixelPetsView.GEMINI_STAR_MINI.size)
        for (row in HomePixelPetsView.GEMINI_STAR_MINI) {
            assertEquals(HomePixelPetsView.GEMINI_MINI_W, row.length)
        }

        val state = HomePixelPetsView.PetPlaygroundState(Random(42))
        val sceneCols = 100
        state.onStageResized(sceneCols)
        assertEquals(HomePixelPetsView.GEMINI_STAR_COUNT, state.geminiStars.size)

        val star = state.geminiStars[0]
        val initialCol = star.col
        val initialRow = star.row
        repeat(20) {
            state.advanceFrame(sceneCols)
        }
        // Star stays completely still at its spot
        assertEquals(initialCol, star.col)
        assertEquals(initialRow, star.row)
        assertTrue(star.visible)

        // Tap first star -> only that star vanishes and later respawns in sky
        val tapCol = star.col + star.width / 2f
        val tapRow = star.row + star.height / 2f
        val target = state.onTap(tapCol, tapRow, sceneCols)
        assertEquals(HomePixelPetsView.TapTarget.GEMINI, target)
        assertFalse(star.visible)
        assertEquals(HomePixelPetsView.GEMINI_POOF_TICKS, star.poofTicks)
        assertTrue(state.geminiStars[1].visible)

        repeat(HomePixelPetsView.GEMINI_RESPAWN_TICKS) {
            state.advanceFrame(sceneCols)
        }
        assertTrue(star.visible)
        assertTrue(star.col in 0..(sceneCols - star.width))
        assertTrue(star.row in HomePixelPetsView.GEMINI_SKY_MIN_ROW..HomePixelPetsView.GEMINI_SKY_MAX_ROW)
    }
}
