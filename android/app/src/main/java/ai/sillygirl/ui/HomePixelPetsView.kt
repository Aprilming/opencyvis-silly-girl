package ai.sillygirl.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import ai.sillygirl.R
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pixel-art pet playground shown on the idle homepage when recent conversations
 * are hidden (count set to 0). Features a scuttling pixel crab and a big pixel
 * whale swimming back and forth, with the whale periodically spraying a pixel
 * rainbow fountain from its back (and on tap).
 */
class HomePixelPetsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    internal companion object {
        const val FRAME_MS = 95L

        // Scene grid height: headroom for rainbow spray + big whale + foreground crab + track.
        const val SCENE_ROWS = 34
        const val MIN_SCENE_COLS = 44

        // Crab sprite (13x8), matching PixelCrabView.
        const val CRAB_W = 13
        const val CRAB_H = 8
        const val CRAB_BASE_ROW = 24
        val CRAB_BODY = arrayOf(
            "...##...##...",
            "....#...#....",
            "..#########..",
            ".###########.",
            "##.#######.##",
            "#############",
            ".###########."
        )
        const val CRAB_LEGS_A = "..#.#.#.#.#.."
        const val CRAB_LEGS_B = ".#.#.#.#.#.#."

        // Big whale sprite (24x12), facing right (mirrored when swimming left).
        // Legend: D=deep blue, B=whale blue, L=belly light, W=eye sparkle, E=eye, C=cheek, F=flipper.
        const val WHALE_W = 24
        const val WHALE_H = 12
        const val WHALE_BASE_ROW = 13
        const val WHALE_BLOWHOLE_COL = 15

        val WHALE_FRAME_A = arrayOf(
            "............DDDDDD......",
            "..........DDBBBBBBDD....",
            ".DDD.....DBBBBBBBBBBDD..",
            ".DBBD...DBBBBBBBBBBBBB..",
            "..DBBD..DBBBBBBBBBBBBBB.",
            "...DBBDDBBBBBBBBBWEBBBB.",
            "....DBBBBBBBBBBBBEEBBBB.",
            "...DBBBBBBBBBBBBBCBBBBB.",
            "..DBBD..DBBBFFBBLLLLLL..",
            "..DDD...DBBBFFBBLLLLL...",
            ".........DBBFFFLLLLL....",
            "..........DDDDLLLL......"
        )

        val WHALE_FRAME_B = arrayOf(
            "............DDDDDD......",
            "..........DDBBBBBBDD....",
            ".........DBBBBBBBBBBDD..",
            "..DDD...DBBBBBBBBBBBBB..",
            "..DBBD..DBBBBBBBBBBBBBB.",
            "...DBBDDBBBBBBBBBWEBBBB.",
            "....DBBBBBBBBBBBBEEBBBB.",
            "....DBBBBBBBBBBBBCBBBBB.",
            "...DBBD.DBBBFFBBLLLLLL..",
            ".DBBBD..DBBFFFBBLLLLL...",
            ".DDDD....DBBFFFLLLLL....",
            "..........DDDDLLLL......"
        )

        // Rainbow spray timing (in animation ticks).
        const val SPRAY_ACTIVE_TICKS = 22
        const val SPRAY_COOLDOWN_TICKS = 16
        const val SPRAY_INITIAL_DELAY_TICKS = 4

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
    }

    private val handler = Handler(Looper.getMainLooper())

    // Crab paints
    private val crabShellPaint = pixelPaint()
    private val crabShadePaint = pixelPaint()
    private val crabEyePaint = pixelPaint()

    // Whale paints
    private val whaleBodyPaint = pixelPaint()
    private val whaleDeepPaint = pixelPaint()
    private val whaleBellyPaint = pixelPaint()
    private val whaleFlipperPaint = pixelPaint()
    private val whaleEyePaint = pixelPaint()
    private val whaleSparklePaint = pixelPaint()
    private val whaleCheekPaint = pixelPaint()

    // Rainbow & stage paints
    private val rainbowPaints: Array<Paint>
    private val wavePaint = pixelPaint()
    private val groundPaint = pixelPaint()

    private var cellSize = 0f
    private var sceneCols = MIN_SCENE_COLS
    private var initializedPositions = false

    // Crab state (in grid cell units)
    internal var crabX = 0f
        private set
    internal var crabDir = 1
        private set
    private var crabLegFrame = 0
    private var crabPauseTicks = 0

    // Whale state (in grid cell units)
    internal var whaleX = 0f
        private set
    internal var whaleDir = -1
        private set
    private var whaleFrame = 0
    private var whalePauseTicks = 0
    private var tickCount = 0

    // Rainbow spray state
    internal var isSprayingRainbow = false
        private set
    internal var sprayTick = 0
        private set
    private var sprayCooldown = SPRAY_INITIAL_DELAY_TICKS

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

        val orange = ContextCompat.getColor(context, R.color.home_tint_orange)
        crabShellPaint.color = orange
        crabShadePaint.color = ColorUtils.blendARGB(orange, Color.BLACK, 0.22f)
        crabEyePaint.color = ColorUtils.blendARGB(orange, Color.BLACK, 0.72f)

        val blue = ContextCompat.getColor(context, R.color.home_tint_blue)
        val cyan = ContextCompat.getColor(context, R.color.home_tint_cyan)
        val pink = ContextCompat.getColor(context, R.color.home_tint_pink)
        whaleBodyPaint.color = blue
        whaleDeepPaint.color = ColorUtils.blendARGB(blue, Color.BLACK, 0.28f)
        whaleFlipperPaint.color = ColorUtils.blendARGB(blue, Color.BLACK, 0.16f)
        whaleBellyPaint.color = ColorUtils.blendARGB(cyan, Color.WHITE, 0.62f)
        whaleEyePaint.color = ColorUtils.blendARGB(blue, Color.BLACK, 0.82f)
        whaleSparklePaint.color = Color.WHITE
        whaleCheekPaint.color = ColorUtils.blendARGB(pink, Color.WHITE, 0.35f)

        rainbowPaints = arrayOf(
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_red)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_orange)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_yellow)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_green)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_cyan)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_blue)),
            pixelPaint(ContextCompat.getColor(context, R.color.home_tint_purple)),
        )

        wavePaint.color = ColorUtils.setAlphaComponent(cyan, 70)
        groundPaint.color = ColorUtils.setAlphaComponent(
            ContextCompat.getColor(context, R.color.home_on_surface_muted),
            65
        )

        // Tap anywhere on the stage to make the whale spray a rainbow immediately.
        setOnClickListener {
            triggerRainbowSpray()
        }
    }

    private fun pixelPaint(color: Int = Color.TRANSPARENT): Paint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
        this.color = color
    }

    /** Immediately start (or restart) the whale's rainbow spray. */
    fun triggerRainbowSpray() {
        isSprayingRainbow = true
        sprayTick = 0
        sprayCooldown = 0
        invalidate()
    }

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
        cellSize = min(availW / MIN_SCENE_COLS.toFloat(), availH / SCENE_ROWS.toFloat())
            .coerceAtLeast(1f)
        sceneCols = (availW / cellSize).toInt().coerceAtLeast(MIN_SCENE_COLS)

        val maxCrabX = maxCrabTravelCols()
        val maxWhaleX = maxWhaleTravelCols()
        if (!initializedPositions) {
            crabX = 0f
            crabDir = 1
            whaleX = maxWhaleX
            whaleDir = -1
            initializedPositions = true
        } else {
            crabX = crabX.coerceIn(0f, maxCrabX)
            whaleX = whaleX.coerceIn(0f, maxWhaleX)
        }
    }

    private fun maxCrabTravelCols(): Float = (sceneCols - CRAB_W).coerceAtLeast(0).toFloat()

    private fun maxWhaleTravelCols(): Float = (sceneCols - WHALE_W).coerceAtLeast(0).toFloat()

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
        tickCount++
        advanceCrab()
        advanceWhale()
        advanceRainbowSpray()
    }

    private fun advanceCrab() {
        val maxTravel = maxCrabTravelCols()
        if (maxTravel <= 0f) return
        if (crabPauseTicks > 0) {
            crabPauseTicks--
            crabLegFrame = crabLegFrame xor 1
            return
        }
        crabX += crabDir * 0.95f
        if (crabX >= maxTravel) {
            crabX = maxTravel
            crabDir = -1
            crabPauseTicks = 2
        } else if (crabX <= 0f) {
            crabX = 0f
            crabDir = 1
            crabPauseTicks = 2
        }
        crabLegFrame = crabLegFrame xor 1
    }

    private fun advanceWhale() {
        val maxTravel = maxWhaleTravelCols()
        if (maxTravel <= 0f) return
        if (whalePauseTicks > 0) {
            whalePauseTicks--
            if (tickCount % 3 == 0) whaleFrame = whaleFrame xor 1
            return
        }
        whaleX += whaleDir * 0.55f
        if (whaleX >= maxTravel) {
            whaleX = maxTravel
            whaleDir = -1
            whalePauseTicks = 3
        } else if (whaleX <= 0f) {
            whaleX = 0f
            whaleDir = 1
            whalePauseTicks = 3
        }
        if (tickCount % 3 == 0) {
            whaleFrame = whaleFrame xor 1
        }
    }

    private fun advanceRainbowSpray() {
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
                isSprayingRainbow = true
                sprayTick = 0
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (cellSize <= 0f) return

        val originX = paddingLeft + (width - paddingLeft - paddingRight - sceneCols * cellSize) / 2f
        val originY = paddingTop + (height - paddingTop - paddingBottom - SCENE_ROWS * cellSize) / 2f

        val whaleBob = if ((tickCount / 4) % 2 == 0) 0 else -1
        val whaleRow = WHALE_BASE_ROW + whaleBob

        drawWaterRipples(canvas, originX, originY)
        if (isSprayingRainbow) {
            drawRainbowSpray(canvas, originX, originY, whaleX.roundToInt(), whaleRow)
        }
        drawWhale(canvas, originX, originY, whaleX.roundToInt(), whaleRow)
        drawGroundTrack(canvas, originX, originY)
        drawCrab(canvas, originX, originY, crabX.roundToInt(), CRAB_BASE_ROW)
    }

    private fun drawWaterRipples(canvas: Canvas, originX: Float, originY: Float) {
        val phase = (tickCount / 3) % 6
        val row = WHALE_BASE_ROW + WHALE_H - 1
        for (col in 0 until sceneCols) {
            val mod = (col + phase) % 6
            if (mod == 0 || mod == 1) {
                drawCell(canvas, col, row, originX, originY, wavePaint)
            }
        }
    }

    private fun drawGroundTrack(canvas: Canvas, originX: Float, originY: Float) {
        val trackRow = CRAB_BASE_ROW + CRAB_H
        for (col in 0 until sceneCols step 2) {
            drawCell(canvas, col, trackRow, originX, originY, groundPaint)
        }
    }

    private fun drawWhale(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        whaleCol: Int,
        whaleRow: Int
    ) {
        val sprite = if (whaleFrame == 0) WHALE_FRAME_A else WHALE_FRAME_B
        val facingRight = whaleDir >= 0
        for (r in sprite.indices) {
            val line = sprite[r]
            for (c in 0 until WHALE_W) {
                val ch = line[c]
                if (ch == '.') continue
                val drawCol = if (facingRight) whaleCol + c else whaleCol + (WHALE_W - 1 - c)
                val paint = when (ch) {
                    'D' -> whaleDeepPaint
                    'B' -> whaleBodyPaint
                    'L' -> whaleBellyPaint
                    'F' -> whaleFlipperPaint
                    'E' -> whaleEyePaint
                    'W' -> whaleSparklePaint
                    'C' -> whaleCheekPaint
                    else -> continue
                }
                drawCell(canvas, drawCol, whaleRow + r, originX, originY, paint)
            }
        }
    }

    private fun drawRainbowSpray(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        whaleCol: Int,
        whaleRow: Int
    ) {
        val blowCol = if (whaleDir >= 0) {
            whaleCol + WHALE_BLOWHOLE_COL
        } else {
            whaleCol + (WHALE_W - 1 - WHALE_BLOWHOLE_COL)
        }
        val blowRow = whaleRow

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
        val leftClawRaised = crabLegFrame == 0
        for (row in CRAB_BODY.indices) {
            val line = CRAB_BODY[row]
            for (col in 0 until CRAB_W) {
                if (line[col] != '#') continue
                if (row == 4 && ((leftClawRaised && col <= 1) || (!leftClawRaised && col >= 11))) {
                    continue
                }
                val paint = when {
                    row == 4 && (col <= 1 || col >= 11) -> crabShadePaint
                    row == 6 -> crabShadePaint
                    else -> crabShellPaint
                }
                drawCell(canvas, crabCol + col, crabRow + row, originX, originY, paint)
            }
        }

        // Raised claw
        drawCell(canvas, crabCol + if (leftClawRaised) 0 else 12, crabRow + 3, originX, originY, crabShadePaint)

        // Alternating legs
        val legs = if (leftClawRaised) CRAB_LEGS_A else CRAB_LEGS_B
        for (col in 0 until CRAB_W) {
            if (legs[col] == '#') {
                drawCell(canvas, crabCol + col, crabRow + 7, originX, originY, crabShadePaint)
            }
        }

        // Pupils shift toward running direction
        val leftPupil = if (crabDir > 0) 4 else 3
        val rightPupil = if (crabDir > 0) 9 else 8
        drawCell(canvas, crabCol + leftPupil, crabRow, originX, originY, crabEyePaint)
        drawCell(canvas, crabCol + rightPupil, crabRow, originX, originY, crabEyePaint)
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
