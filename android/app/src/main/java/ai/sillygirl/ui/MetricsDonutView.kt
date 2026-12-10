package ai.sillygirl.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import ai.sillygirl.R

/**
 * Minimal segmented ring used by the context inspector. Values are relative;
 * the caller supplies already-converted colours so light/dark are handled by
 * resource lookup.
 */
class MetricsDonutView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    data class Slice(val value: Float, val color: Int)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val slicePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val bounds = RectF()
    private var slices: List<Slice> = emptyList()

    init {
        trackPaint.color = ContextCompat.getColor(context, R.color.metrics_donut_track)
    }

    fun setSlices(slices: List<Slice>) {
        this.slices = slices.filter { it.value > 0f }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return

        val stroke = size * 0.11f
        trackPaint.strokeWidth = stroke
        slicePaint.strokeWidth = stroke

        val inset = stroke / 2f + size * 0.015f
        bounds.set(inset, inset, size - inset, size - inset)

        canvas.drawArc(bounds, 0f, 360f, false, trackPaint)

        val total = slices.sumOf { it.value.toDouble() }.toFloat()
        if (total <= 0f) return

        val gap = if (slices.size > 1) 1.6f else 0f
        var start = -90f
        for (slice in slices) {
            val sweep = slice.value / total * 360f
            val drawSweep = (sweep - gap).coerceAtLeast(0.8f)
            slicePaint.color = slice.color
            canvas.drawArc(bounds, start + gap / 2f, drawSweep, false, slicePaint)
            start += sweep
        }
    }
}
