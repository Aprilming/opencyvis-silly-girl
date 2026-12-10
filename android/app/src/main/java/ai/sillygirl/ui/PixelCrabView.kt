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
 * Tiny pixel-art crab that scuttles left and right on the transcript's loading
 * row. It replaces the generic spinner: movement, alternating legs and a raised
 * claw trade places every frame so the row feels alive without being noisy.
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

        /** Rows 0-6; row 7 holds the alternating legs. */
        val BODY = arrayOf(
            "...##...##...",
            "....#...#....",
            "..#########..",
            ".###########.",
            "##.#######.##",
            "#############",
            ".###########."
        )
        val LEGS_A = "..#.#.#.#.#.."
        val LEGS_B = ".#.#.#.#.#.#."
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
        val shell = ContextCompat.getColor(context, R.color.home_tint_orange)
        shellPaint.color = shell
        shadePaint.color = ColorUtils.blendARGB(shell, Color.BLACK, 0.22f)
        eyePaint.color = ColorUtils.blendARGB(shell, Color.BLACK, 0.72f)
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
        val leftClawRaised = legFrame == 0

        for (row in BODY.indices) {
            val line = BODY[row]
            for (col in 0 until GRID_W) {
                if (line[col] != '#') continue
                // The outer claw lifts on alternating frames.
                if (row == 4 && ((leftClawRaised && col <= 1) || (!leftClawRaised && col >= 11))) {
                    continue
                }
                val paint = when {
                    row == 4 && (col <= 1 || col >= 11) -> shadePaint
                    row == 6 -> shadePaint
                    else -> shellPaint
                }
                drawCell(canvas, col, row, left, top, paint)
            }
        }

        // Raised claw shares the body's top edge.
        drawCell(canvas, if (leftClawRaised) 0 else 12, 3, left, top, shadePaint)

        val legs = if (leftClawRaised) LEGS_A else LEGS_B
        for (col in 0 until GRID_W) {
            if (legs[col] == '#') drawCell(canvas, col, 7, left, top, shadePaint)
        }

        // Pupils shift toward the running direction so the turn is readable.
        val leftPupil = if (direction > 0) 4 else 3
        val rightPupil = if (direction > 0) 9 else 8
        drawCell(canvas, leftPupil, 0, left, top, eyePaint)
        drawCell(canvas, rightPupil, 0, left, top, eyePaint)
    }

    private fun drawCell(canvas: Canvas, col: Int, row: Int, originX: Float, originY: Float, paint: Paint) {
        val l = (originX + col * cellSize).roundToInt().toFloat()
        val t = (originY + row * cellSize).roundToInt().toFloat()
        val r = (originX + (col + 1) * cellSize).roundToInt().toFloat()
        val b = (originY + (row + 1) * cellSize).roundToInt().toFloat()
        canvas.drawRect(l, t, r, b, paint)
    }
}
