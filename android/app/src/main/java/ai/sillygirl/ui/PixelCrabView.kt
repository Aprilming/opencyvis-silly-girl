package ai.sillygirl.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tiny Anthropic Clawd-style pixel crab that scuttles left and right on the
 * transcript's loading row. Flat blocky head, side arms, shifting dark eyes
 * and two pairs of stubby alternating legs keep the row alive without noise.
 */
class PixelCrabView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private companion object {
        const val GRID_W = 13
        const val GRID_H = 8
        const val FRAME_MS = 90L

        /** Rows 0-6; row 7 holds the alternating tips of the 4 stubby legs. */
        val BODY = arrayOf(
            "..#########..",
            "..#########..",
            "#############",
            "#############",
            "..#########..",
            "..#########..",
            "..#.#...#.#.."
        )
        const val LEGS_A = "..#.....#...."
        const val LEGS_B = "....#.....#.."
    }

    private val handler = Handler(Looper.getMainLooper())

    private val shellPaint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }
    private val shadePaint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }
    private val eyePaint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }

    private var cellSize = 0f
    private var offsetX = 0f
    private var direction = 1
    private var legFrame = 0
    private var pauseTicks = 0
    private var animating = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animating) return
            advance()
            invalidate()
            handler.postDelayed(this, FRAME_MS)
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        isClickable = false
        shellPaint.color = Color.parseColor("#D97757")
        shadePaint.color = Color.parseColor("#BD5F42")
        eyePaint.color = Color.parseColor("#1C1917")
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimating()
    }

    override fun onDetachedFromWindow() {
        stopAnimating()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow) startAnimating() else stopAnimating()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isAttachedToWindow) startAnimating() else stopAnimating()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val availW = w - paddingLeft - paddingRight
        val availH = h - paddingTop - paddingBottom
        cellSize = min(availW / GRID_W.toFloat(), availH / GRID_H.toFloat())
            .coerceAtLeast(0f)
        offsetX = offsetX.coerceIn(0f, maxTravelPx())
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

    private fun stepPx(): Float = cellSize

    private fun maxTravelPx(): Float {
        val spriteW = GRID_W * cellSize
        return (width - paddingLeft - paddingRight - spriteW).coerceAtLeast(0f)
    }

    /** One pixel-cell of travel per tick, with a beat spent turning at each edge. */
    private fun advance() {
        val travel = maxTravelPx()
        if (travel <= 0f) return
        if (pauseTicks > 0) {
            pauseTicks--
            legFrame = legFrame xor 1
            return
        }
        offsetX += direction * stepPx()
        if (offsetX >= travel) {
            offsetX = travel
            direction = -1
            pauseTicks = 1
        } else if (offsetX <= 0f) {
            offsetX = 0f
            direction = 1
            pauseTicks = 1
        }
        legFrame = legFrame xor 1
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (cellSize <= 0f) return

        val left = paddingLeft + offsetX
        val top = paddingTop + (height - paddingTop - paddingBottom - GRID_H * cellSize) / 2f
        val frameA = legFrame == 0

        for (row in BODY.indices) {
            val line = BODY[row]
            for (col in 0 until GRID_W) {
                if (line[col] != '#') continue
                val paint = if (row == 5 || row == 6) shadePaint else shellPaint
                drawCell(canvas, col, row, left, top, paint)
            }
        }

        val legs = if (frameA) LEGS_A else LEGS_B
        for (col in 0 until GRID_W) {
            if (legs[col] == '#') drawCell(canvas, col, 7, left, top, shadePaint)
        }

        // Classic Clawd dark rectangular eyes (1x2), shifting toward running direction.
        val leftEye = if (direction > 0) 5 else 3
        val rightEye = if (direction > 0) 9 else 7
        drawCell(canvas, leftEye, 1, left, top, eyePaint)
        drawCell(canvas, leftEye, 2, left, top, eyePaint)
        drawCell(canvas, rightEye, 1, left, top, eyePaint)
        drawCell(canvas, rightEye, 2, left, top, eyePaint)
    }

    private fun drawCell(canvas: Canvas, col: Int, row: Int, originX: Float, originY: Float, paint: Paint) {
        val l = (originX + col * cellSize).roundToInt().toFloat()
        val t = (originY + row * cellSize).roundToInt().toFloat()
        val r = (originX + (col + 1) * cellSize).roundToInt().toFloat()
        val b = (originY + (row + 1) * cellSize).roundToInt().toFloat()
        canvas.drawRect(l, t, r, b, paint)
    }
}
