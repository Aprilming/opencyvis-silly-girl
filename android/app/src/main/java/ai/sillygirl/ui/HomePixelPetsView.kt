package ai.sillygirl.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import ai.sillygirl.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Pixel-art pet playground shown on the idle homepage when recent conversations
 * are hidden (count set to 0). Features a scuttling pixel crab and a big pixel
 * whale swimming back and forth, with the whale periodically spraying a pixel
 * rainbow fountain from its back. Tapping either pet startles it and makes it
 * dash away!
 */
class HomePixelPetsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    internal companion object {
        const val FRAME_MS = 95L

        // Scene grid height: high sky (Gemini) + open spray space + wavy sea (Whale) + winding beach (Crab).
        const val SCENE_ROWS = 90
        const val MIN_SCENE_COLS = 44

        // Anthropic Clawd-style pixel crab sprite (13x8): flat blocky head, side arms,
        // dark eyes shifting with direction, and two pairs of stubby legs with a center gap.
        const val CRAB_W = 13
        const val CRAB_H = 8
        const val CRAB_MIN_ROW = 70
        const val CRAB_MAX_ROW = 78
        const val CRAB_BASE_ROW = 74
        const val CRAB_NORMAL_SPEED_Y = 0.28f
        const val CRAB_FLEE_SPEED_Y = 0.75f
        const val BEACH_MID_ROW = 70
        const val BEACH_BOTTOM_ROW = 88
        val CRAB_BODY = arrayOf(
            "..#########..",
            "..#########..",
            "#############",
            "#############",
            "..#########..",
            "..#########..",
            "..#.#...#.#.."
        )
        const val CRAB_LEGS_A = "..#.....#...."
        const val CRAB_LEGS_B = "....#.....#.."

        // DeepSeek-inspired pixel whale sprite (22x13), facing right (mirrored when swimming left).
        // Legend: B=DeepSeek royal blue, H=top highlight, S=flipper shade, L=light belly, W=eye white, E=pupil.
        const val WHALE_W = 22
        const val WHALE_H = 13
        const val WHALE_BASE_ROW = 40
        const val WHALE_BLOWHOLE_COL = 14
        const val WHALE_BLOWHOLE_ROW_OFFSET = 2

        val WHALE_FRAME_A = arrayOf(
            ".BB...BB..............",
            "BBBB.BBBB.............",
            ".BBBBBBB....HHHHH.....",
            "...BBBB...HHBBBBBBB...",
            "....BBB..BBBBBBBBBBB..",
            "....BBBBBBBBBBBBBBBBB.",
            ".....BBBBBBBBBBBBWWBB.",
            ".....BBBBBBBBBBBBWEBB.",
            "......BBBBBBBBBBBBBBB.",
            ".......BBBBBBBBLLLLL..",
            "........SSBBBBLLLLL...",
            ".........SSSBBLLLL....",
            "..........SSS........."
        )

        val WHALE_FRAME_B = arrayOf(
            "......................",
            ".BB...BB..............",
            "BBBB.BBBB...HHHHH.....",
            ".BBBBBBB..HHBBBBBBB...",
            "...BBBB..BBBBBBBBBBB..",
            "....BBBBBBBBBBBBBBBBB.",
            ".....BBBBBBBBBBBBWWBB.",
            ".....BBBBBBBBBBBBWEBB.",
            "......BBBBBBBBBBBBBBB.",
            ".......BBBBBBBBLLLLL..",
            "........SSBBBBLLLLL...",
            "........SSSBBBLLLL....",
            ".........SSS.........."
        )

        // Rainbow spray timing (in animation ticks).
        const val SPRAY_ACTIVE_TICKS = 22
        const val SPRAY_COOLDOWN_TICKS = 16
        const val SPRAY_INITIAL_DELAY_TICKS = 4

        // Tap-to-flee & vanish/respawn tuning.
        const val MAX_CELL_DP = 2.6f
        const val HIT_PADDING_COLS = 5f
        const val HIT_PADDING_ROWS = 5f
        const val CRAB_NORMAL_SPEED = 0.95f
        const val CRAB_FLEE_SPEED = 2.8f
        const val CRAB_FLEE_TICKS = 10
        const val CRAB_RESPAWN_TICKS = 22
        const val WHALE_NORMAL_SPEED = 0.55f
        const val WHALE_FLEE_SPEED = 2.2f
        const val WHALE_FLEE_TICKS = 12
        const val WHALE_RESPAWN_TICKS = 24
        const val PET_POOF_TICKS = 4
        const val ALERT_SHOW_TICKS = 8

        // Offsets (dx, dy above blowhole) for each of the 7 rainbow bands on the right half
        // of the fountain; the left half mirrors dx. Outer bands arch higher and wider.
        val RAINBOW_BAND_ARCS: Array<Array<Pair<Int, Int>>> = arrayOf(
            // 0: Red (outermost top arc)
            arrayOf(1 to 8, 2 to 9, 3 to 10, 4 to 10, 5 to 10, 6 to 9, 7 to 8, 8 to 6, 9 to 4),
            // 1: Orange
            arrayOf(1 to 7, 2 to 8, 3 to 9, 4 to 9, 5 to 9, 6 to 8, 7 to 7, 8 to 5),
            // 2: Yellow
            arrayOf(1 to 6, 2 to 7, 3 to 8, 4 to 8, 5 to 8, 6 to 7, 7 to 6),
            // 3: Green
            arrayOf(1 to 5, 2 to 6, 3 to 7, 4 to 7, 5 to 7, 6 to 6),
            // 4: Cyan
            arrayOf(1 to 4, 2 to 5, 3 to 6, 4 to 6, 5 to 6),
            // 5: Blue
            arrayOf(1 to 3, 2 to 4, 3 to 5, 4 to 5),
            // 6: Purple (innermost arc)
            arrayOf(1 to 2, 2 to 3, 3 to 4)
        )

        // 5x4 pixel heart and 3x3 mini heart sprites.
        val HEART_BIG = arrayOf(
            ".#.#.",
            "#####",
            ".###.",
            "..#.."
        )
        val HEART_SMALL = arrayOf(
            "#.#",
            "###",
            ".#."
        )

        // 8 radial directions (dx, dy) for confetti/firework burst.
        val CONFETTI_DIRS = arrayOf(
            0 to -1, 1 to -1, 1 to 0, 1 to 1,
            0 to 1, -1 to 1, -1 to 0, -1 to -1
        )

        // Gemini 4-point concave sparkle stars staying still high in the sky (4 stars).
        // Legend: C=cyan, B=Gemini blue, P=violet, K=rose tip, W=glowing core.
        const val GEMINI_W = 9
        const val GEMINI_H = 9
        const val GEMINI_MINI_W = 5
        const val GEMINI_MINI_H = 5
        const val GEMINI_STAR_COUNT = 4
        const val GEMINI_SKY_MIN_ROW = 0
        const val GEMINI_SKY_MAX_ROW = 4
        const val GEMINI_POOF_TICKS = 4
        const val GEMINI_RESPAWN_TICKS = 10

        val GEMINI_STAR = arrayOf(
            "....C....",
            "....C....",
            "...CBC...",
            "..CBBBC..",
            "PPBWWWBCC",
            "..PBBBP..",
            "...PBP...",
            "....P....",
            "....K...."
        )

        val GEMINI_STAR_MINI = arrayOf(
            "..C..",
            ".CBC.",
            "PBWBC",
            ".PBP.",
            "..K.."
        )
    }

    internal enum class TapTarget { CRAB, WHALE, GEMINI, EMPTY }
    internal enum class SprayEffect { RAINBOW, HEARTS, STARS, CONFETTI }

    internal data class GeminiSkyStar(
        var col: Int,
        var row: Int,
        val big: Boolean,
        var visible: Boolean = true,
        var hiddenTicks: Int = 0,
        var poofTicks: Int = 0,
        var poofCol: Int = 0,
        var poofRow: Int = 0
    ) {
        val width: Int get() = if (big) GEMINI_W else GEMINI_MINI_W
        val height: Int get() = if (big) GEMINI_H else GEMINI_MINI_H
    }

    /** Pure Kotlin state machine for crab, whale, Gemini sky star, spray, and tap logic. */
    internal class PetPlaygroundState(private val random: Random = Random.Default) {
        private var initializedPositions = false

        var crabX = 0f
            internal set
        var crabY = CRAB_BASE_ROW.toFloat()
            internal set
        var crabDir = 1
            internal set
        var crabDirY = 1
            internal set
        var crabLegFrame = 0
            private set
        var crabPauseTicks = 0
            private set
        var crabFleeTicks = 0
            private set
        var crabAlertTicks = 0
            private set
        var crabVisible = true
            private set
        var crabHiddenTicks = 0
            private set
        var crabPoofTicks = 0
            private set
        var crabPoofCol = 0
            private set
        var crabPoofRow = 0
            private set

        var whaleX = 0f
            internal set
        var whaleDir = -1
            internal set
        var whaleFrame = 0
            private set
        var whalePauseTicks = 0
            private set
        var whaleFleeTicks = 0
            private set
        var whaleAlertTicks = 0
            private set
        var whaleVisible = true
            private set
        var whaleHiddenTicks = 0
            private set
        var whalePoofTicks = 0
            private set
        var whalePoofCol = 0
            private set
        var whalePoofRow = 0
            private set

        // Stationary twinkling Gemini stars in the sky
        val geminiStars = mutableListOf<GeminiSkyStar>()

        var tickCount = 0
            private set

        var isSprayingRainbow = false
            private set
        var currentSprayEffect = SprayEffect.RAINBOW
            private set
        private var nextSprayIndex = 0
        var sprayTick = 0
            private set
        var sprayCooldown = SPRAY_INITIAL_DELAY_TICKS
            private set

        fun onStageResized(sceneCols: Int) {
            val maxCrabX = maxCrabTravelCols(sceneCols)
            val maxWhaleX = maxWhaleTravelCols(sceneCols)
            if (!initializedPositions) {
                crabX = (maxCrabX * 0.1f).coerceIn(0f, maxCrabX)
                crabY = CRAB_BASE_ROW.toFloat()
                crabDir = 1
                crabDirY = 1
                whaleX = (maxWhaleX * 0.85f).coerceIn(0f, maxWhaleX)
                whaleDir = -1
                initGeminiStars(sceneCols)
                initializedPositions = true
            } else {
                crabX = crabX.coerceIn(0f, maxCrabX)
                crabY = crabY.coerceIn(CRAB_MIN_ROW.toFloat(), CRAB_MAX_ROW.toFloat())
                whaleX = whaleX.coerceIn(0f, maxWhaleX)
                for (star in geminiStars) {
                    val maxCol = (sceneCols - star.width).coerceAtLeast(0)
                    star.col = star.col.coerceIn(0, maxCol)
                }
            }
        }

        private fun initGeminiStars(sceneCols: Int) {
            geminiStars.clear()
            // Spread 4 stars high across the top sky (2 big + 2 mini)
            val fractions = floatArrayOf(0.10f, 0.36f, 0.65f, 0.88f)
            val rows = intArrayOf(1, 4, 0, 3)
            val isBig = booleanArrayOf(true, false, true, false)
            for (i in 0 until GEMINI_STAR_COUNT) {
                val big = isBig[i]
                val w = if (big) GEMINI_W else GEMINI_MINI_W
                val maxCol = (sceneCols - w).coerceAtLeast(0)
                val col = (maxCol * fractions[i]).roundToInt().coerceIn(0, maxCol)
                val row = rows[i].coerceIn(GEMINI_SKY_MIN_ROW, GEMINI_SKY_MAX_ROW)
                geminiStars.add(GeminiSkyStar(col = col, row = row, big = big))
            }
        }

        fun whaleRow(): Int {
            val whaleBob = if ((tickCount / 4) % 2 == 0) 0 else -1
            return WHALE_BASE_ROW + whaleBob
        }

        fun triggerRainbowSpray() {
            val effects = SprayEffect.entries
            currentSprayEffect = effects[nextSprayIndex % effects.size]
            nextSprayIndex = (nextSprayIndex + 1) % effects.size
            isSprayingRainbow = true
            sprayTick = 0
            sprayCooldown = 0
        }

        /**
         * Handle a tap in scene grid coordinates.
         * Tapping the crab or whale startles it so it flees away from the tap;
         * tapping empty space triggers the whale's rainbow spray.
         */
        fun onTap(touchCol: Float, touchRow: Float, sceneCols: Int): TapTarget {
            // Check Gemini stars in the sky first (any visible star).
            for (star in geminiStars) {
                if (!star.visible) continue
                if (isInsideBox(
                        touchCol, touchRow,
                        star.col.toFloat(), star.row.toFloat(),
                        star.width.toFloat(), star.height.toFloat()
                    )
                ) {
                    star.poofCol = star.col + star.width / 2
                    star.poofRow = star.row + star.height / 2
                    star.poofTicks = GEMINI_POOF_TICKS
                    star.visible = false
                    star.hiddenTicks = GEMINI_RESPAWN_TICKS
                    return TapTarget.GEMINI
                }
            }

            // Check foreground crab.
            if (crabVisible && isInsideBox(
                    touchCol, touchRow,
                    crabX, crabY,
                    CRAB_W.toFloat(), CRAB_H.toFloat()
                )
            ) {
                val maxCrabX = maxCrabTravelCols(sceneCols)
                val crabCenterX = crabX + CRAB_W / 2f
                val crabCenterY = crabY + CRAB_H / 2f
                var fleeDirX = if (touchCol < crabCenterX) 1 else -1
                if (fleeDirX > 0 && crabX >= maxCrabX - 1f) fleeDirX = -1
                if (fleeDirX < 0 && crabX <= 1f) fleeDirX = 1

                var fleeDirY = if (touchRow < crabCenterY) 1 else -1
                if (fleeDirY > 0 && crabY >= CRAB_MAX_ROW - 0.5f) fleeDirY = -1
                if (fleeDirY < 0 && crabY <= CRAB_MIN_ROW + 0.5f) fleeDirY = 1

                crabDir = fleeDirX
                crabDirY = fleeDirY
                crabPauseTicks = 0
                crabFleeTicks = CRAB_FLEE_TICKS
                crabAlertTicks = ALERT_SHOW_TICKS
                return TapTarget.CRAB
            }

            // Check big whale.
            val currentWhaleRow = whaleRow().toFloat()
            if (whaleVisible && isInsideBox(
                    touchCol, touchRow,
                    whaleX, currentWhaleRow,
                    WHALE_W.toFloat(), WHALE_H.toFloat()
                )
            ) {
                val maxWhaleX = maxWhaleTravelCols(sceneCols)
                val whaleCenter = whaleX + WHALE_W / 2f
                var fleeDir = if (touchCol < whaleCenter) 1 else -1
                if (fleeDir > 0 && whaleX >= maxWhaleX - 1f) fleeDir = -1
                if (fleeDir < 0 && whaleX <= 1f) fleeDir = 1
                whaleDir = fleeDir
                whalePauseTicks = 0
                whaleFleeTicks = WHALE_FLEE_TICKS
                whaleAlertTicks = ALERT_SHOW_TICKS
                triggerRainbowSpray()
                return TapTarget.WHALE
            }

            if (whaleVisible) {
                triggerRainbowSpray()
            }
            return TapTarget.EMPTY
        }

        fun advanceFrame(sceneCols: Int) {
            tickCount++
            advanceCrab(sceneCols)
            advanceWhale(sceneCols)
            advanceGemini(sceneCols)
            advanceRainbowSpray()
        }

        private fun advanceGemini(sceneCols: Int) {
            for (star in geminiStars) {
                if (star.poofTicks > 0) star.poofTicks--
                if (!star.visible) {
                    if (star.hiddenTicks > 0) star.hiddenTicks--
                    if (star.hiddenTicks <= 0) {
                        respawnGeminiStar(star, sceneCols)
                    }
                }
            }
        }

        private fun respawnGeminiStar(star: GeminiSkyStar, sceneCols: Int) {
            val maxCol = (sceneCols - star.width).coerceAtLeast(0)
            val prevCol = star.col
            var chosenCol = if (maxCol > 0) random.nextInt(maxCol + 1) else 0
            var chosenRow = random.nextInt(GEMINI_SKY_MIN_ROW, GEMINI_SKY_MAX_ROW + 1)

            // Try a few times to land away from its previous spot and other stars
            repeat(5) {
                val candCol = if (maxCol > 0) random.nextInt(maxCol + 1) else 0
                val candRow = random.nextInt(GEMINI_SKY_MIN_ROW, GEMINI_SKY_MAX_ROW + 1)
                val farFromSelf = maxCol <= star.width * 2 || abs(candCol - prevCol) >= star.width
                val farFromOthers = geminiStars.none { other ->
                    other !== star &&
                        abs(other.col - candCol) < GEMINI_W &&
                        abs(other.row - candRow) < GEMINI_H
                }
                chosenCol = candCol
                chosenRow = candRow
                if (farFromSelf && farFromOthers) return@repeat
            }

            star.col = chosenCol
            star.row = chosenRow
            star.visible = true
        }

        private fun advanceCrab(sceneCols: Int) {
            if (crabPoofTicks > 0) crabPoofTicks--
            val maxTravel = maxCrabTravelCols(sceneCols)
            if (!crabVisible) {
                if (crabHiddenTicks > 0) crabHiddenTicks--
                if (crabHiddenTicks <= 0) {
                    val enterFromLeft = random.nextBoolean()
                    crabX = if (enterFromLeft) 0f else maxTravel
                    crabDir = if (enterFromLeft) 1 else -1
                    crabY = random.nextInt(CRAB_MIN_ROW, CRAB_MAX_ROW + 1).toFloat()
                    crabDirY = if (random.nextBoolean()) 1 else -1
                    crabPauseTicks = 0
                    crabVisible = true
                }
                return
            }
            if (maxTravel <= 0f) return
            if (crabAlertTicks > 0) crabAlertTicks--
            if (crabPauseTicks > 0 && crabFleeTicks <= 0) {
                crabPauseTicks--
                crabLegFrame = crabLegFrame xor 1
                return
            }
            val fleeing = crabFleeTicks > 0
            val speedX = if (fleeing) {
                crabFleeTicks--
                CRAB_FLEE_SPEED
            } else {
                CRAB_NORMAL_SPEED
            }
            val speedY = if (fleeing) CRAB_FLEE_SPEED_Y else CRAB_NORMAL_SPEED_Y

            crabX += crabDir * speedX
            val hitEdge = crabX >= maxTravel || crabX <= 0f
            if (crabX >= maxTravel) {
                crabX = maxTravel
                crabDir = -1
                crabPauseTicks = if (fleeing) 0 else 2
            } else if (crabX <= 0f) {
                crabX = 0f
                crabDir = 1
                crabPauseTicks = if (fleeing) 0 else 2
            }

            // Move forward & backward (up & down) across the winding beach
            crabY += crabDirY * speedY
            if (crabY >= CRAB_MAX_ROW.toFloat()) {
                crabY = CRAB_MAX_ROW.toFloat()
                crabDirY = -1
            } else if (crabY <= CRAB_MIN_ROW.toFloat()) {
                crabY = CRAB_MIN_ROW.toFloat()
                crabDirY = 1
            } else if (!fleeing && tickCount % 19 == 0 && random.nextInt(3) == 0) {
                crabDirY = -crabDirY
            }
            crabLegFrame = crabLegFrame xor 1

            // After fleeing for a burst (or hitting edge while fleeing), burrow & disappear
            if (fleeing && (crabFleeTicks <= 0 || hitEdge)) {
                crabPoofCol = crabX.roundToInt() + CRAB_W / 2
                crabPoofRow = crabY.roundToInt() + CRAB_H / 2
                crabPoofTicks = PET_POOF_TICKS
                crabFleeTicks = 0
                crabAlertTicks = 0
                crabVisible = false
                crabHiddenTicks = CRAB_RESPAWN_TICKS
            }
        }

        private fun advanceWhale(sceneCols: Int) {
            if (whalePoofTicks > 0) whalePoofTicks--
            val maxTravel = maxWhaleTravelCols(sceneCols)
            if (!whaleVisible) {
                if (whaleHiddenTicks > 0) whaleHiddenTicks--
                if (whaleHiddenTicks <= 0) {
                    val enterFromLeft = random.nextBoolean()
                    whaleX = if (enterFromLeft) 0f else maxTravel
                    whaleDir = if (enterFromLeft) 1 else -1
                    whalePauseTicks = 0
                    whaleVisible = true
                    // Small surfacing splash
                    whalePoofCol = whaleX.roundToInt() + WHALE_W / 2
                    whalePoofRow = whaleRow() + WHALE_H / 2
                    whalePoofTicks = PET_POOF_TICKS
                }
                return
            }
            if (maxTravel <= 0f) return
            if (whaleAlertTicks > 0) whaleAlertTicks--
            if (whalePauseTicks > 0 && whaleFleeTicks <= 0) {
                whalePauseTicks--
                if (tickCount % 3 == 0) whaleFrame = whaleFrame xor 1
                return
            }
            val fleeing = whaleFleeTicks > 0
            val speed = if (fleeing) {
                whaleFleeTicks--
                WHALE_FLEE_SPEED
            } else {
                WHALE_NORMAL_SPEED
            }
            whaleX += whaleDir * speed
            val hitEdge = whaleX >= maxTravel || whaleX <= 0f
            if (whaleX >= maxTravel) {
                whaleX = maxTravel
                whaleDir = -1
                whalePauseTicks = if (fleeing) 0 else 3
            } else if (whaleX <= 0f) {
                whaleX = 0f
                whaleDir = 1
                whalePauseTicks = if (fleeing) 0 else 3
            }
            if (fleeing || tickCount % 3 == 0) {
                whaleFrame = whaleFrame xor 1
            }

            // After fleeing for a burst (or hitting edge while fleeing), dive underwater & disappear
            if (fleeing && (whaleFleeTicks <= 0 || hitEdge)) {
                whalePoofCol = whaleX.roundToInt() + WHALE_W / 2
                whalePoofRow = whaleRow() + WHALE_H / 2
                whalePoofTicks = PET_POOF_TICKS
                whaleFleeTicks = 0
                whaleAlertTicks = 0
                whaleVisible = false
                whaleHiddenTicks = WHALE_RESPAWN_TICKS
                isSprayingRainbow = false
                sprayTick = 0
                sprayCooldown = SPRAY_COOLDOWN_TICKS
            }
        }

        private fun advanceRainbowSpray() {
            if (!whaleVisible) {
                isSprayingRainbow = false
                return
            }
            if (isSprayingRainbow) {
                sprayTick++
                if (sprayTick >= SPRAY_ACTIVE_TICKS) {
                    isSprayingRainbow = false
                    sprayTick = 0
                    sprayCooldown = SPRAY_COOLDOWN_TICKS
                }
            } else {
                if (sprayCooldown > 0) {
                    sprayCooldown--
                }
                if (sprayCooldown <= 0) {
                    triggerRainbowSpray()
                }
            }
        }

        private fun maxCrabTravelCols(sceneCols: Int): Float =
            (sceneCols - CRAB_W).coerceAtLeast(0).toFloat()

        private fun maxWhaleTravelCols(sceneCols: Int): Float =
            (sceneCols - WHALE_W).coerceAtLeast(0).toFloat()

        private fun isInsideBox(
            col: Float,
            row: Float,
            left: Float,
            top: Float,
            w: Float,
            h: Float
        ): Boolean =
            col >= left - HIT_PADDING_COLS &&
                col <= left + w + HIT_PADDING_COLS &&
                row >= top - HIT_PADDING_ROWS &&
                row <= top + h + HIT_PADDING_ROWS
    }

    private val handler = Handler(Looper.getMainLooper())

    // Crab paints
    private val crabShellPaint = pixelPaint()
    private val crabShadePaint = pixelPaint()
    private val crabEyePaint = pixelPaint()

    // Whale paints (DeepSeek royal-blue palette)
    private val whaleBodyPaint = pixelPaint()
    private val whaleHighlightPaint = pixelPaint()
    private val whaleShadePaint = pixelPaint()
    private val whaleBellyPaint = pixelPaint()
    private val whaleEyePaint = pixelPaint()
    private val whaleWhitePaint = pixelPaint()

    // Rainbow, hearts, stars, confetti & stage paints
    private val rainbowPaints: Array<Paint>
    private val heartPinkPaint = pixelPaint()
    private val heartRedPaint = pixelPaint()
    private val heartSoftPaint = pixelPaint()
    private val starGoldPaint = pixelPaint()
    private val starWarmPaint = pixelPaint()
    private val geminiCyanPaint = pixelPaint()
    private val geminiBluePaint = pixelPaint()
    private val geminiPurplePaint = pixelPaint()
    private val geminiRosePaint = pixelPaint()
    private val alertPaint = pixelPaint()
    private val waveBackPaint = pixelPaint()
    private val waveFrontPaint = pixelPaint()
    private val waveFoamPaint = pixelPaint()
    private val sandEdgePaint = pixelPaint()
    private val sandFillPaint = pixelPaint()
    private val sandSpeckPaint = pixelPaint()

    private var cellSize = 0f
    private var sceneCols = MIN_SCENE_COLS
    internal val state = PetPlaygroundState()

    private var animating = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animating) return
            advanceFrame()
            invalidate()
            handler.postDelayed(this, FRAME_MS)
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        isClickable = true

        // Anthropic Clawd terracotta-coral palette
        val clawdCoral = Color.parseColor("#D97757")
        crabShellPaint.color = clawdCoral
        crabShadePaint.color = Color.parseColor("#BD5F42")
        crabEyePaint.color = Color.parseColor("#1C1917")

        val orange = ContextCompat.getColor(context, R.color.home_tint_orange)

        val cyan = ContextCompat.getColor(context, R.color.home_tint_cyan)
        val deepseekBlue = Color.parseColor("#4D6BFE")
        whaleBodyPaint.color = deepseekBlue
        whaleHighlightPaint.color = Color.parseColor("#7B93FF")
        whaleShadePaint.color = Color.parseColor("#3853D6")
        whaleBellyPaint.color = Color.parseColor("#DCE4FF")
        whaleEyePaint.color = Color.parseColor("#1A2340")
        whaleWhitePaint.color = Color.WHITE

        rainbowPaints = arrayOf(
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_red)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_orange)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_yellow)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_green)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_cyan)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_blue)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_purple)),
        )

        val pink = ContextCompat.getColor(context, R.color.home_tint_pink)
        val red = ContextCompat.getColor(context, R.color.home_tint_red)
        val yellow = ContextCompat.getColor(context, R.color.home_tint_yellow)
        heartPinkPaint.color = pink
        heartRedPaint.color = red
        heartSoftPaint.color = ColorUtils.blendARGB(pink, Color.WHITE, 0.45f)
        starGoldPaint.color = yellow
        starWarmPaint.color = orange

        // Gemini sparkle gradient palette (cyan -> Google blue -> violet -> rose)
        geminiCyanPaint.color = Color.parseColor("#38BDF8")
        geminiBluePaint.color = Color.parseColor("#4285F4")
        geminiPurplePaint.color = Color.parseColor("#9B72CB")
        geminiRosePaint.color = Color.parseColor("#D96570")

        alertPaint.color = red
        waveBackPaint.color = ColorUtils.setAlphaComponent(deepseekBlue, 52)
        waveFrontPaint.color = ColorUtils.setAlphaComponent(cyan, 95)
        waveFoamPaint.color = ColorUtils.setAlphaComponent(Color.WHITE, 150)

        val sandBrown = ContextCompat.getColor(context, R.color.home_tint_brown)
        sandEdgePaint.color = ColorUtils.setAlphaComponent(sandBrown, 125)
        sandFillPaint.color = ColorUtils.setAlphaComponent(sandBrown, 42)
        sandSpeckPaint.color = ColorUtils.setAlphaComponent(sandBrown, 95)
    }

    private fun pixelPaint(color: Int = Color.TRANSPARENT): Paint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
        this.color = color
    }

    /** Immediately start (or restart) the whale's rainbow spray. */
    fun triggerRainbowSpray() {
        state.triggerRainbowSpray()
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                if (cellSize > 0f) {
                    val touchCol = (event.x - stageOriginX()) / cellSize
                    val touchRow = (event.y - stageOriginY()) / cellSize
                    state.onTap(touchCol, touchRow, sceneCols)
                    invalidate()
                }
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun stageOriginX(): Float =
        paddingLeft + (width - paddingLeft - paddingRight - sceneCols * cellSize) / 2f

    private fun stageOriginY(): Float =
        paddingTop + (height - paddingTop - paddingBottom - SCENE_ROWS * cellSize) / 2f

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isShown) startAnimating()
    }

    override fun onDetachedFromWindow() {
        stopAnimating()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown && isAttachedToWindow) startAnimating() else stopAnimating()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown && isAttachedToWindow) startAnimating() else stopAnimating()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateMetrics(w, h)
    }

    internal fun updateMetrics(w: Int, h: Int) {
        val availW = (w - paddingLeft - paddingRight).coerceAtLeast(0)
        val availH = (h - paddingTop - paddingBottom).coerceAtLeast(0)
        if (availW <= 0 || availH <= 0) {
            cellSize = 0f
            return
        }
        val maxCellPx = MAX_CELL_DP * resources.displayMetrics.density
        cellSize = min(availW / MIN_SCENE_COLS.toFloat(), availH / SCENE_ROWS.toFloat())
            .coerceAtMost(maxCellPx)
            .coerceAtLeast(1f)
        sceneCols = (availW / cellSize).toInt().coerceAtLeast(MIN_SCENE_COLS)
        state.onStageResized(sceneCols)
    }

    private fun startAnimating() {
        if (animating) return
        animating = true
        handler.postDelayed(frameRunnable, FRAME_MS)
    }

    private fun stopAnimating() {
        animating = false
        handler.removeCallbacks(frameRunnable)
    }

    /** Advance crab, whale, and rainbow spray by one tick. */
    internal fun advanceFrame() {
        state.advanceFrame(sceneCols)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (cellSize <= 0f) return

        val originX = stageOriginX()
        val originY = stageOriginY()

        val whaleRow = state.whaleRow()
        val whaleCol = state.whaleX.roundToInt()
        val crabCol = state.crabX.roundToInt()
        val crabRow = state.crabY.roundToInt()

        for (star in state.geminiStars) {
            if (star.visible) {
                drawGeminiStar(canvas, originX, originY, star)
            } else if (star.poofTicks > 0) {
                drawGeminiPoof(canvas, originX, originY, star)
            }
        }
        if (state.whaleVisible && state.isSprayingRainbow) {
            drawWhaleSpray(canvas, originX, originY, whaleCol, whaleRow)
        }
        drawOceanWavesBack(canvas, originX, originY)
        if (state.whaleVisible) {
            drawWhale(canvas, originX, originY, whaleCol, whaleRow)
        }
        if (state.whalePoofTicks > 0) {
            drawSplashPoof(canvas, originX, originY, state.whalePoofCol, state.whalePoofRow, state.whalePoofTicks, waveFrontPaint, waveFoamPaint)
        }
        drawOceanWavesFront(canvas, originX, originY)
        if (state.whaleVisible && state.whaleAlertTicks > 0) {
            val alertCol = if (state.whaleDir >= 0) whaleCol + WHALE_W - 4 else whaleCol + 3
            drawAlertMark(canvas, originX, originY, alertCol, whaleRow - 2)
        }
        drawWindingBeach(canvas, originX, originY)
        if (state.crabVisible) {
            drawCrab(canvas, originX, originY, crabCol, crabRow)
        }
        if (state.crabPoofTicks > 0) {
            drawSplashPoof(canvas, originX, originY, state.crabPoofCol, state.crabPoofRow, state.crabPoofTicks, sandEdgePaint, crabShellPaint)
        }
        if (state.crabVisible && state.crabAlertTicks > 0) {
            drawAlertMark(canvas, originX, originY, crabCol + CRAB_W / 2, crabRow - 5)
        }
    }

    private fun drawSplashPoof(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        cx: Int,
        cy: Int,
        ticksLeft: Int,
        primaryPaint: Paint,
        accentPaint: Paint
    ) {
        val step = PET_POOF_TICKS - ticksLeft + 1 // 1..4
        drawCellIfInBounds(canvas, cx - step * 2, cy - step, originX, originY, primaryPaint)
        drawCellIfInBounds(canvas, cx + step * 2, cy - step, originX, originY, primaryPaint)
        drawCellIfInBounds(canvas, cx - step, cy - step - 1, originX, originY, accentPaint)
        drawCellIfInBounds(canvas, cx + step, cy - step - 1, originX, originY, accentPaint)
        if (step <= 2) {
            drawCellIfInBounds(canvas, cx, cy - step, originX, originY, accentPaint)
        }
    }

    private fun drawAlertMark(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        col: Int,
        topRow: Int
    ) {
        // Crisp 1x4 pixel exclamation mark: bar (2px) + gap (1px) + dot (1px)
        drawCellIfInBounds(canvas, col, topRow, originX, originY, alertPaint)
        drawCellIfInBounds(canvas, col, topRow + 1, originX, originY, alertPaint)
        drawCellIfInBounds(canvas, col, topRow + 3, originX, originY, alertPaint)
    }

    private fun drawGeminiStar(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        star: GeminiSkyStar
    ) {
        val sprite = if (star.big) GEMINI_STAR else GEMINI_STAR_MINI
        val w = star.width
        for (r in sprite.indices) {
            val line = sprite[r]
            for (c in 0 until w) {
                val ch = line[c]
                if (ch == '.') continue
                val paint = when (ch) {
                    'C' -> geminiCyanPaint
                    'B' -> geminiBluePaint
                    'P' -> geminiPurplePaint
                    'K' -> geminiRosePaint
                    'W' -> whaleWhitePaint
                    else -> continue
                }
                drawCellIfInBounds(canvas, star.col + c, star.row + r, originX, originY, paint)
            }
        }
    }

    private fun drawGeminiPoof(canvas: Canvas, originX: Float, originY: Float, star: GeminiSkyStar) {
        val step = GEMINI_POOF_TICKS - star.poofTicks + 1 // 1..4
        val cx = star.poofCol
        val cy = star.poofRow
        drawCellIfInBounds(canvas, cx - step, cy - step, originX, originY, geminiCyanPaint)
        drawCellIfInBounds(canvas, cx + step, cy - step, originX, originY, geminiBluePaint)
        drawCellIfInBounds(canvas, cx - step, cy + step, originX, originY, geminiPurplePaint)
        drawCellIfInBounds(canvas, cx + step, cy + step, originX, originY, geminiRosePaint)
        if (step <= 2) {
            drawCellIfInBounds(canvas, cx, cy, originX, originY, whaleWhitePaint)
        }
    }

    private fun drawOceanWavesBack(canvas: Canvas, originX: Float, originY: Float) {
        val baseRow = WHALE_BASE_ROW + WHALE_H - 3
        val phase = state.tickCount * 0.28
        for (col in 0 until sceneCols) {
            val waveOffset = (sin(col * 0.26 + phase) * 1.4).roundToInt()
            val crestRow = baseRow + waveOffset
            drawCellIfInBounds(canvas, col, crestRow, originX, originY, waveBackPaint)
            drawCellIfInBounds(canvas, col, crestRow + 1, originX, originY, waveBackPaint)
        }
    }

    private fun drawOceanWavesFront(canvas: Canvas, originX: Float, originY: Float) {
        val baseRow = WHALE_BASE_ROW + WHALE_H - 1
        val phase = -state.tickCount * 0.34
        for (col in 0 until sceneCols) {
            val raw = sin(col * 0.30 + phase) * 1.6 + cos(col * 0.14 - phase * 0.5) * 0.6
            val crestRow = baseRow + raw.roundToInt()
            // White sea-foam pixels on the highest wave peaks
            if (raw <= -1.3 && (col + state.tickCount / 2) % 3 == 0) {
                drawCellIfInBounds(canvas, col, crestRow - 1, originX, originY, waveFoamPaint)
            }
            drawCellIfInBounds(canvas, col, crestRow, originX, originY, waveFrontPaint)
            drawCellIfInBounds(canvas, col, crestRow + 1, originX, originY, waveBackPaint)
        }
    }

    private fun beachShoreRow(col: Int): Int {
        val curve = sin(col * 0.11) * 2.6 + cos(col * 0.055 + 0.8) * 1.4
        return (BEACH_MID_ROW + curve.roundToInt()).coerceIn(BEACH_MID_ROW - 4, BEACH_MID_ROW + 4)
    }

    private fun drawWindingBeach(canvas: Canvas, originX: Float, originY: Float) {
        for (col in 0 until sceneCols) {
            val topRow = beachShoreRow(col)
            // Winding shoreline edge
            drawCellIfInBounds(canvas, col, topRow, originX, originY, sandEdgePaint)
            // Soft sand fill below the winding shoreline
            for (r in (topRow + 1)..BEACH_BOTTOM_ROW) {
                val isSpeck = ((col * 7 + r * 13) % 29 == 0) && r > topRow + 1
                drawCellIfInBounds(
                    canvas, col, r, originX, originY,
                    if (isSpeck) sandSpeckPaint else sandFillPaint
                )
            }
        }
    }

    private fun drawWhale(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        whaleCol: Int,
        whaleRow: Int
    ) {
        val sprite = if (state.whaleFrame == 0) WHALE_FRAME_A else WHALE_FRAME_B
        val facingRight = state.whaleDir >= 0
        for (r in sprite.indices) {
            val line = sprite[r]
            for (c in 0 until WHALE_W) {
                val ch = line[c]
                if (ch == '.') continue
                val drawCol = if (facingRight) whaleCol + c else whaleCol + (WHALE_W - 1 - c)
                val paint = when (ch) {
                    'B' -> whaleBodyPaint
                    'H' -> whaleHighlightPaint
                    'S' -> whaleShadePaint
                    'L' -> whaleBellyPaint
                    'E' -> whaleEyePaint
                    'W' -> whaleWhitePaint
                    else -> continue
                }
                drawCell(canvas, drawCol, whaleRow + r, originX, originY, paint)
            }
        }
    }

    private fun drawWhaleSpray(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        whaleCol: Int,
        whaleRow: Int
    ) {
        val blowCol = if (state.whaleDir >= 0) {
            whaleCol + WHALE_BLOWHOLE_COL
        } else {
            whaleCol + (WHALE_W - 1 - WHALE_BLOWHOLE_COL)
        }
        val blowRow = whaleRow + WHALE_BLOWHOLE_ROW_OFFSET

        when (state.currentSprayEffect) {
            SprayEffect.RAINBOW -> drawRainbowSpray(canvas, originX, originY, blowCol, blowRow)
            SprayEffect.HEARTS -> drawHeartSpray(canvas, originX, originY, blowCol, blowRow)
            SprayEffect.STARS -> drawStarSpray(canvas, originX, originY, blowCol, blowRow)
            SprayEffect.CONFETTI -> drawConfettiSpray(canvas, originX, originY, blowCol, blowRow)
        }
    }

    private fun drawHeartSpray(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        blowCol: Int,
        blowRow: Int
    ) {
        val t = state.sprayTick
        // Rising pink mist jet at start
        if (t < 4) {
            for (h in 1..(t + 1) * 2) {
                val p = if ((h + t) % 2 == 0) heartPinkPaint else heartSoftPaint
                drawCellIfInBounds(canvas, blowCol, blowRow - h, originX, originY, p)
            }
            return
        }

        val rise = ((t - 3) / 2).coerceAtMost(6)
        val sway = if (t % 4 < 2) 0 else 1

        // Central big pink heart rising from blowhole
        if (t < 19) {
            drawMiniSprite(
                canvas, HEART_BIG,
                blowCol - 2 + (if (sway == 0) 0 else 1),
                blowRow - 5 - rise,
                originX, originY,
                if (t % 6 < 3) heartPinkPaint else heartRedPaint
            )
        }

        // Left & right mini hearts floating outward
        if (t in 6..20) {
            val spread = ((t - 5) / 2).coerceAtMost(6)
            val sideLift = ((t - 5) / 3).coerceAtMost(4)
            drawMiniSprite(
                canvas, HEART_SMALL,
                blowCol - 4 - spread,
                blowRow - 4 - sideLift,
                originX, originY,
                heartRedPaint
            )
            drawMiniSprite(
                canvas, HEART_SMALL,
                blowCol + 2 + spread,
                blowRow - 5 - sideLift,
                originX, originY,
                heartPinkPaint
            )
        }

        // Soft floating pixel sparkles
        if (t in 5..18) {
            val sparkRise = (t - 4) / 2
            drawCellIfInBounds(canvas, blowCol - 2 - sparkRise / 2, blowRow - 2 - sparkRise, originX, originY, heartSoftPaint)
            drawCellIfInBounds(canvas, blowCol + 2 + sparkRise / 2, blowRow - 3 - sparkRise, originX, originY, heartSoftPaint)
        }
    }

    private fun drawStarSpray(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        blowCol: Int,
        blowRow: Int
    ) {
        val t = state.sprayTick
        // Rising golden sparkle trail
        if (t < 4) {
            for (h in 1..(t + 1) * 2) {
                val p = if ((h + t) % 2 == 0) starGoldPaint else whaleWhitePaint
                drawCellIfInBounds(canvas, blowCol, blowRow - h, originX, originY, p)
            }
            return
        }

        val rise = ((t - 3) / 2).coerceAtMost(6)
        val spread = ((t - 3) / 2).coerceAtMost(7)
        val twinkle = t % 2 == 0

        // Center big 5x5 star
        if (t < 19) {
            drawPixelStar(
                canvas,
                blowCol,
                blowRow - 5 - rise,
                big = twinkle,
                outerPaint = starGoldPaint,
                corePaint = whaleWhitePaint,
                originX = originX,
                originY = originY
            )
        }

        // Left & right twinkling stars arching outward
        if (t in 5..20) {
            drawPixelStar(
                canvas,
                blowCol - 3 - spread,
                blowRow - 4 - rise / 2,
                big = !twinkle,
                outerPaint = starWarmPaint,
                corePaint = starGoldPaint,
                originX = originX,
                originY = originY
            )
            drawPixelStar(
                canvas,
                blowCol + 3 + spread,
                blowRow - 5 - rise / 2,
                big = !twinkle,
                outerPaint = starGoldPaint,
                corePaint = whaleWhitePaint,
                originX = originX,
                originY = originY
            )
        }

        // Extra tiny twinkling stardust dots
        if (t in 7..21) {
            val dustShift = (t - 6) / 2
            val p1 = if (twinkle) whaleWhitePaint else starGoldPaint
            val p2 = if (twinkle) starGoldPaint else starWarmPaint
            drawCellIfInBounds(canvas, blowCol - 1 - dustShift, blowRow - 8 - dustShift / 2, originX, originY, p1)
            drawCellIfInBounds(canvas, blowCol + 1 + dustShift, blowRow - 7 - dustShift / 2, originX, originY, p2)
            drawCellIfInBounds(canvas, blowCol - 5 - dustShift / 2, blowRow - 2, originX, originY, p2)
            drawCellIfInBounds(canvas, blowCol + 5 + dustShift / 2, blowRow - 2, originX, originY, p1)
        }
    }

    private fun drawConfettiSpray(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        blowCol: Int,
        blowRow: Int
    ) {
        val t = state.sprayTick
        val burstCenterRow = blowRow - 8

        // Phase 1 (ticks 0..4): firework rocket shoots straight up with sparkling tail
        if (t < 5) {
            val tipRow = blowRow - (t + 1) * 2
            drawCellIfInBounds(canvas, blowCol, tipRow, originX, originY, whaleWhitePaint)
            drawCellIfInBounds(canvas, blowCol, tipRow + 1, originX, originY, starGoldPaint)
            if (t >= 1) {
                drawCellIfInBounds(canvas, blowCol, tipRow + 2, originX, originY, starWarmPaint)
            }
            return
        }

        // Phase 2 (ticks 5..14): colorful radial firework burst expanding outward
        if (t < 15) {
            val radius = ((t - 4) * 0.85f).roundToInt().coerceIn(1, 7)
            if (t <= 7) {
                // Bright flash at center
                drawCellIfInBounds(canvas, blowCol, burstCenterRow, originX, originY, whaleWhitePaint)
            }
            for (i in CONFETTI_DIRS.indices) {
                val (dx, dy) = CONFETTI_DIRS[i]
                val paint = rainbowPaints[(i + t / 2) % rainbowPaints.size]
                drawCellIfInBounds(canvas, blowCol + dx * radius, burstCenterRow + dy * radius, originX, originY, paint)
                if (radius >= 3) {
                    val innerR = radius - 2
                    val innerPaint = rainbowPaints[(i + 3) % rainbowPaints.size]
                    drawCellIfInBounds(canvas, blowCol + dx * innerR, burstCenterRow + dy * innerR, originX, originY, innerPaint)
                }
            }
            return
        }

        // Phase 3 (ticks 15..21): festive confetti flutters gently downward
        val fall = t - 14 // 1..7
        val radius = 6 + fall / 3
        for (i in CONFETTI_DIRS.indices) {
            val (dx, dy) = CONFETTI_DIRS[i]
            // Blink out alternate confetti pieces near the end
            if (fall >= 5 && (i + t) % 2 == 0) continue
            val sway = if ((i + t) % 2 == 0) 0 else 1
            val c = blowCol + dx * radius + sway
            val r = burstCenterRow + dy * (radius / 2) + fall
            val paint = rainbowPaints[i % rainbowPaints.size]
            drawCellIfInBounds(canvas, c, r, originX, originY, paint)
        }
    }

    private fun drawMiniSprite(
        canvas: Canvas,
        sprite: Array<String>,
        leftCol: Int,
        topRow: Int,
        originX: Float,
        originY: Float,
        paint: Paint
    ) {
        for (r in sprite.indices) {
            val line = sprite[r]
            for (c in line.indices) {
                if (line[c] == '#') {
                    drawCellIfInBounds(canvas, leftCol + c, topRow + r, originX, originY, paint)
                }
            }
        }
    }

    private fun drawPixelStar(
        canvas: Canvas,
        centerCol: Int,
        centerRow: Int,
        big: Boolean,
        outerPaint: Paint,
        corePaint: Paint,
        originX: Float,
        originY: Float
    ) {
        drawCellIfInBounds(canvas, centerCol, centerRow, originX, originY, corePaint)
        drawCellIfInBounds(canvas, centerCol - 1, centerRow, originX, originY, outerPaint)
        drawCellIfInBounds(canvas, centerCol + 1, centerRow, originX, originY, outerPaint)
        drawCellIfInBounds(canvas, centerCol, centerRow - 1, originX, originY, outerPaint)
        drawCellIfInBounds(canvas, centerCol, centerRow + 1, originX, originY, outerPaint)
        if (big) {
            drawCellIfInBounds(canvas, centerCol - 2, centerRow, originX, originY, outerPaint)
            drawCellIfInBounds(canvas, centerCol + 2, centerRow, originX, originY, outerPaint)
            drawCellIfInBounds(canvas, centerCol, centerRow - 2, originX, originY, outerPaint)
            drawCellIfInBounds(canvas, centerCol, centerRow + 2, originX, originY, outerPaint)
        }
    }

    private fun drawRainbowSpray(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        blowCol: Int,
        blowRow: Int
    ) {
        val sprayTick = state.sprayTick

        // Phase 1 (ticks 0..4): rising rainbow geyser stem
        if (sprayTick < 5) {
            val stemHeight = (sprayTick + 1) * 2
            for (h in 1..stemHeight) {
                val colorIdx = (h + sprayTick) % rainbowPaints.size
                drawCellIfInBounds(canvas, blowCol, blowRow - h, originX, originY, rainbowPaints[colorIdx])
            }
            return
        }

        // Phase 2 (ticks 5..16): full blooming rainbow fountain with shimmering stem + 7-color arcs
        if (sprayTick < 17) {
            // Central shimmering water-rainbow jet
            for (h in 1..7) {
                val colorIdx = (h + sprayTick) % rainbowPaints.size
                drawCellIfInBounds(canvas, blowCol, blowRow - h, originX, originY, rainbowPaints[colorIdx])
            }
            // Progressively extend arc length from center outward
            val arcProgress = (sprayTick - 4).coerceAtMost(9)
            for (bandIdx in RAINBOW_BAND_ARCS.indices) {
                val band = RAINBOW_BAND_ARCS[bandIdx]
                val paint = rainbowPaints[bandIdx]
                val maxStep = min(arcProgress, band.size)
                for (i in 0 until maxStep) {
                    val (dx, dy) = band[i]
                    drawCellIfInBounds(canvas, blowCol + dx, blowRow - dy, originX, originY, paint)
                    drawCellIfInBounds(canvas, blowCol - dx, blowRow - dy, originX, originY, paint)
                }
            }
            // Animated rainbow sparkles falling off the outer tips
            if (arcProgress >= 7) {
                val dropShift = sprayTick % 2
                val sparkRight = blowCol + 9 + dropShift
                val sparkLeft = blowCol - 9 - dropShift
                val sparkRow = blowRow - 2 + dropShift
                drawCellIfInBounds(canvas, sparkRight, sparkRow, originX, originY, rainbowPaints[sprayTick % rainbowPaints.size])
                drawCellIfInBounds(canvas, sparkLeft, sparkRow, originX, originY, rainbowPaints[(sprayTick + 3) % rainbowPaints.size])
            }
            return
        }

        // Phase 3 (ticks 17..21): rainbow droplets drift outward/downward and dissipate
        val fadeStep = sprayTick - 16 // 1..5
        for (bandIdx in RAINBOW_BAND_ARCS.indices) {
            val band = RAINBOW_BAND_ARCS[bandIdx]
            val paint = rainbowPaints[bandIdx]
            val startIdx = (fadeStep + bandIdx / 2).coerceAtMost(band.size)
            for (i in startIdx until band.size) {
                val (dx, dy) = band[i]
                val dropY = (dy - fadeStep / 2).coerceAtLeast(1)
                drawCellIfInBounds(canvas, blowCol + dx + fadeStep / 2, blowRow - dropY, originX, originY, paint)
                drawCellIfInBounds(canvas, blowCol - dx - fadeStep / 2, blowRow - dropY, originX, originY, paint)
            }
        }
    }

    private fun drawCrab(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        crabCol: Int,
        crabRow: Int
    ) {
        val frameA = state.crabLegFrame == 0
        // Slight 1px bounce when fleeing so the startled scuttle feels energetic
        val bodyRowOffset = if (state.crabFleeTicks > 0 && !frameA) -1 else 0

        for (row in CRAB_BODY.indices) {
            val line = CRAB_BODY[row]
            val drawRow = if (row < 6) crabRow + row + bodyRowOffset else crabRow + row
            for (col in 0 until CRAB_W) {
                if (line[col] != '#') continue
                val paint = when {
                    row == 5 || row == 6 -> crabShadePaint
                    else -> crabShellPaint
                }
                drawCell(canvas, crabCol + col, drawRow, originX, originY, paint)
            }
        }

        // Alternating lower tips of the 4 stubby legs
        val legs = if (frameA) CRAB_LEGS_A else CRAB_LEGS_B
        for (col in 0 until CRAB_W) {
            if (legs[col] == '#') {
                drawCell(canvas, crabCol + col, crabRow + 7, originX, originY, crabShadePaint)
            }
        }

        // Classic Clawd dark rectangular eyes (1x2), shifting toward running direction
        val leftEyeCol = if (state.crabDir > 0) 5 else 3
        val rightEyeCol = if (state.crabDir > 0) 9 else 7
        drawCell(canvas, crabCol + leftEyeCol, crabRow + 1 + bodyRowOffset, originX, originY, crabEyePaint)
        drawCell(canvas, crabCol + leftEyeCol, crabRow + 2 + bodyRowOffset, originX, originY, crabEyePaint)
        drawCell(canvas, crabCol + rightEyeCol, crabRow + 1 + bodyRowOffset, originX, originY, crabEyePaint)
        drawCell(canvas, crabCol + rightEyeCol, crabRow + 2 + bodyRowOffset, originX, originY, crabEyePaint)
    }

    private fun drawCellIfInBounds(
        canvas: Canvas,
        col: Int,
        row: Int,
        originX: Float,
        originY: Float,
        paint: Paint
    ) {
        if (col < 0 || col >= sceneCols || row < 0 || row >= SCENE_ROWS) return
        drawCell(canvas, col, row, originX, originY, paint)
    }

    private fun drawCell(
        canvas: Canvas,
        col: Int,
        row: Int,
        originX: Float,
        originY: Float,
        paint: Paint
    ) {
        val l = (originX + col * cellSize).roundToInt().toFloat()
        val t = (originY + row * cellSize).roundToInt().toFloat()
        val r = (originX + (col + 1) * cellSize).roundToInt().toFloat()
        val b = (originY + (row + 1) * cellSize).roundToInt().toFloat()
        canvas.drawRect(l, t, r, b, paint)
    }
}
