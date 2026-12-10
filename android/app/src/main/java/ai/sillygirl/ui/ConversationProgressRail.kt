package ai.sillygirl.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Slim, draggable progress rail shown at the right edge of the chat transcript.
 *
 * Each user turn gets a node on the rail. Dragging inside the rail jumps the
 * attached [RecyclerView] to the matching message and shows a preview of the
 * nearest user prompt, so long conversations can be browsed quickly.
 */
class ConversationProgressRail @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Marker(val position: Int, val preview: String)

    private var recycler: RecyclerView? = null
    private var markerProvider: (() -> List<Marker>)? = null
    private var adapterObserver: RecyclerView.AdapterDataObserver? = null

    private var markers: List<Marker> = emptyList()
    private var itemCount = 0

    private var isScrubbing = false
    private var scrubFraction = 0f
    private var scrollFraction = 0f
    private var activeMarker: Marker? = null
    private var lastScrolledPosition = -1

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private fun dp(value: Float): Float = value * density
    private fun sp(value: Float): Float = value * scaledDensity

    private val railCenterX: Float get() = width - dp(14f)
    private val railHitLeft: Float get() = width - dp(34f)
    private val railTop: Float get() = paddingTop + dp(14f)
    private val railBottom: Float get() = height - paddingBottom - dp(14f)
    private val railHeight: Float get() = (railBottom - railTop).coerceAtLeast(1f)

    private fun color(resId: Int) = ContextCompat.getColor(context, resId)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val activeNodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val previewPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12.5f)
    }
    private val captionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
        letterSpacing = 0.04f
    }

    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
            if (isScrubbing) return
            updateScrollFraction(rv)
            invalidate()
        }
    }

    init {
        alpha = 0f
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        contentDescription = context.getString(R.string.conversation_rail_cd)
        applyThemeColors()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyThemeColors()
        invalidate()
    }

    private fun applyThemeColors() {
        val accent = color(R.color.home_primary)
        trackPaint.color = ColorUtils.setAlphaComponent(color(R.color.home_outline_strong), 170)
        nodePaint.color = ColorUtils.setAlphaComponent(accent, 150)
        activeNodePaint.color = accent
        haloPaint.color = ColorUtils.setAlphaComponent(accent, 38)
        thumbPaint.color = ColorUtils.setAlphaComponent(color(R.color.home_on_surface), 70)
        bubblePaint.color = color(R.color.home_surface)
        bubbleStrokePaint.color = color(R.color.home_outline)
        previewPaint.color = color(R.color.home_on_surface)
        captionPaint.color = color(R.color.home_on_surface_muted)
    }

    /**
     * Binds this rail to [recyclerView]. [provider] is queried whenever the
     * adapter changes and must return a marker per user turn, in adapter
     * position order.
     */
    fun attach(recyclerView: RecyclerView, provider: () -> List<Marker>) {
        detach()
        recycler = recyclerView
        markerProvider = provider

        recyclerView.addOnScrollListener(scrollListener)
        val observer = object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = refresh()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = refresh()
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = refresh()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = refresh()
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = refresh()
        }
        adapterObserver = observer
        recyclerView.adapter?.registerAdapterDataObserver(observer)

        refresh()
        recyclerView.post {
            recycler?.let {
                updateScrollFraction(it)
                invalidate()
            }
        }
    }

    private fun detach() {
        recycler?.let { rv ->
            rv.removeOnScrollListener(scrollListener)
            adapterObserver?.let { observer ->
                rv.adapter?.unregisterAdapterDataObserver(observer)
            }
        }
        adapterObserver = null
        recycler = null
    }

    override fun onDetachedFromWindow() {
        detach()
        super.onDetachedFromWindow()
    }

    private fun refresh() {
        val rv = recycler ?: return
        itemCount = rv.adapter?.itemCount ?: 0
        markers = markerProvider?.invoke()
            .orEmpty()
            .filter { it.position in 0 until itemCount }
            .distinctBy { it.position }

        val shouldShow = itemCount > 3 && markers.isNotEmpty()
        if (shouldShow) {
            val wasVisible = visibility == VISIBLE
            visibility = VISIBLE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            if (!wasVisible) {
                alpha = 0f
                animate().alpha(1f).setDuration(180).start()
            }
        } else {
            animate().cancel()
            isScrubbing = false
            activeMarker = null
            alpha = 0f
            visibility = GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        updateScrollFraction(rv)
        rv.post {
            recycler?.let {
                updateScrollFraction(it)
                invalidate()
            }
        }
        invalidate()
    }

    private fun updateScrollFraction(rv: RecyclerView) {
        val range = rv.computeVerticalScrollRange()
        val extent = rv.computeVerticalScrollExtent()
        val scrollable = range - extent
        scrollFraction = if (scrollable <= 0) {
            0f
        } else {
            (rv.computeVerticalScrollOffset().toFloat() / scrollable).coerceIn(0f, 1f)
        }
    }

    private fun fractionForPosition(position: Int): Float =
        if (itemCount <= 1) 0f else position.toFloat() / (itemCount - 1)

    private fun positionForFraction(fraction: Float): Int =
        (fraction * (itemCount - 1).coerceAtLeast(0)).roundToInt()
            .coerceIn(0, (itemCount - 1).coerceAtLeast(0))

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (itemCount <= 0 || markers.isEmpty()) return

        val cx = railCenterX
        val top = railTop
        val bottom = railBottom

        // Track
        val trackWidth = dp(3f)
        canvas.drawRoundRect(
            cx - trackWidth / 2f,
            top,
            cx + trackWidth / 2f,
            bottom,
            trackWidth / 2f,
            trackWidth / 2f,
            trackPaint
        )

        // Scroll thumb, drawn under the nodes so turn markers stay legible.
        val thumbHeight = dp(36f)
        val usableHeight = (railHeight - thumbHeight).coerceAtLeast(0f)
        val thumbTop = top + (if (isScrubbing) scrubFraction else scrollFraction) * usableHeight
        canvas.drawRoundRect(
            cx - dp(2.5f),
            thumbTop,
            cx + dp(2.5f),
            thumbTop + thumbHeight,
            dp(2.5f),
            dp(2.5f),
            thumbPaint
        )

        // One node per user turn.
        for (marker in markers) {
            val y = top + fractionForPosition(marker.position) * railHeight
            val isActive = isScrubbing && marker == activeMarker
            if (isActive) {
                canvas.drawCircle(cx, y, dp(9f), haloPaint)
            }
            canvas.drawCircle(cx, y, dp(2.6f), if (isActive) activeNodePaint else nodePaint)
        }

        if (isScrubbing) {
            drawPreviewBubble(canvas)
        }
    }

    private fun drawPreviewBubble(canvas: Canvas) {
        val marker = activeMarker ?: return
        val preview = marker.preview
            .replace('\n', ' ')
            .trim()
            .ifEmpty { context.getString(R.string.conversation_rail_image) }

        val maxBubbleWidth = dp(198f)
        val paddingH = dp(12f)
        val paddingV = dp(10f)
        val captionGap = dp(4f)
        val textWidth = (maxBubbleWidth - paddingH * 2f).roundToInt().coerceAtLeast(1)

        val layout = StaticLayout.Builder
            .obtain(preview, 0, preview.length, previewPaint, textWidth)
            .setMaxLines(3)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.08f)
            .build()

        val markerIndex = markers.indexOf(marker).coerceAtLeast(0) + 1
        val caption = context.getString(
            R.string.conversation_rail_count,
            markerIndex,
            markers.size
        )
        val captionHeight = captionPaint.descent() - captionPaint.ascent()
        val bubbleHeight = paddingV + captionHeight + captionGap + layout.height + paddingV

        val bubbleRight = railCenterX - dp(14f)
        val bubbleLeft = bubbleRight - maxBubbleWidth
        val thumbCenter = railTop +
            (if (isScrubbing) scrubFraction else scrollFraction) * railHeight
        val topLimit = paddingTop + dp(8f)
        val bottomLimit = (height - paddingBottom - dp(8f) - bubbleHeight)
            .coerceAtLeast(topLimit)
        val bubbleTop = (thumbCenter - bubbleHeight / 2f).coerceIn(topLimit, bottomLimit)

        val rect = RectF(bubbleLeft, bubbleTop, bubbleRight, bubbleTop + bubbleHeight)
        val radius = dp(14f)
        canvas.drawRoundRect(rect, radius, radius, bubblePaint)
        canvas.drawRoundRect(rect, radius, radius, bubbleStrokePaint)

        val captionBaseline = bubbleTop + paddingV - captionPaint.ascent()
        canvas.drawText(caption, bubbleLeft + paddingH, captionBaseline, captionPaint)

        canvas.save()
        canvas.translate(
            bubbleLeft + paddingH,
            bubbleTop + paddingV + captionHeight + captionGap
        )
        layout.draw(canvas)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (visibility != VISIBLE || itemCount <= 0) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.x < railHitLeft) return false
                isScrubbing = true
                lastScrolledPosition = -1
                parent?.requestDisallowInterceptTouchEvent(true)
                updateScrub(event.y)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isScrubbing) return false
                updateScrub(event.y)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isScrubbing) return false
                isScrubbing = false
                activeMarker = null
                lastScrolledPosition = -1
                parent?.requestDisallowInterceptTouchEvent(false)
                recycler?.let { updateScrollFraction(it) }
                invalidate()
                return true
            }
        }
        return false
    }

    private fun updateScrub(y: Float) {
        val rv = recycler ?: return
        scrubFraction = ((y - railTop) / railHeight).coerceIn(0f, 1f)

        val target = positionForFraction(scrubFraction)
        activeMarker = markers.minByOrNull { abs(it.position - target) }

        if (target != lastScrolledPosition) {
            lastScrolledPosition = target
            val layoutManager = rv.layoutManager as? LinearLayoutManager
            if (layoutManager != null) {
                layoutManager.scrollToPositionWithOffset(target, 0)
            } else {
                rv.scrollToPosition(target)
            }
        }
        invalidate()
    }
}
