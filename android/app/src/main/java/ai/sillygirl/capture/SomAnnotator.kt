package ai.sillygirl.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Base64
import ai.sillygirl.accessibility.UiBounds
import ai.sillygirl.accessibility.UiElement
import kotlin.math.max
import kotlin.math.min

/**
 * Draws Set-of-Marks (SoM) bounding boxes and numbered badges onto screenshots
 * so vision-language models can match visual targets directly to `[id]` entries
 * and their precomputed `center=(x,y)` coordinates in the UI element list.
 */
object SomAnnotator {

    private const val MAX_MARKS = 60
    private const val MIN_ELEMENT_PX = 8
    private const val MAX_AREA_RATIO = 0.85f
    private const val OVERLAP_IOU_THRESHOLD = 0.7f
    private const val JPEG_QUALITY = 85

    private val PALETTE = intArrayOf(
        Color.rgb(239, 68, 68),   // Red
        Color.rgb(37, 99, 235),   // Blue
        Color.rgb(22, 163, 74),   // Green
        Color.rgb(234, 88, 12),   // Orange
        Color.rgb(147, 51, 234),  // Purple
        Color.rgb(13, 148, 136),  // Teal
    )

    /**
     * Select a clean, non-redundant subset of [elements] to draw on the screenshot.
     * Prioritizes interactive controls (clickable / editable / checkable) and skips
     * tiny or full-screen container elements.
     */
    fun selectMarkableElements(
        elements: List<UiElement>,
        displayWidth: Int,
        displayHeight: Int,
        maxMarks: Int = MAX_MARKS,
    ): List<UiElement> {
        if (elements.isEmpty() || displayWidth <= 0 || displayHeight <= 0) return emptyList()
        val screenArea = displayWidth.toFloat() * displayHeight.toFloat()
        val selected = mutableListOf<UiElement>()

        fun isValidSize(el: UiElement): Boolean {
            val w = el.bounds.width
            val h = el.bounds.height
            if (w < MIN_ELEMENT_PX || h < MIN_ELEMENT_PX) return false
            val area = w.toFloat() * h.toFloat()
            return area / screenArea <= MAX_AREA_RATIO
        }

        // Pass 1: interactive elements
        for (el in elements) {
            if (selected.size >= maxMarks) break
            if (!el.isClickableOrEditable || !isValidSize(el)) continue
            if (selected.none { iou(it.bounds, el.bounds) > OVERLAP_IOU_THRESHOLD }) {
                selected.add(el)
            }
        }

        // Pass 2: non-scrollable labeled elements that don't heavily overlap pass 1
        if (selected.size < maxMarks) {
            for (el in elements) {
                if (selected.size >= maxMarks) break
                if (el.isClickableOrEditable) continue
                if (el.attrs.contains("scrollable")) continue
                if (el.text.isNullOrBlank() && el.contentDescription.isNullOrBlank()) continue
                if (!isValidSize(el)) continue
                if (selected.none { iou(it.bounds, el.bounds) > OVERLAP_IOU_THRESHOLD }) {
                    selected.add(el)
                }
            }
        }

        return selected
    }

    /**
     * Draw Set-of-Marks boxes and `[id]` labels onto [screenshotBase64].
     * Returns null if decoding fails or no elements are markable.
     */
    fun annotateBase64(
        screenshotBase64: String,
        elements: List<UiElement>,
        displayWidth: Int,
        displayHeight: Int,
    ): String? {
        val markable = selectMarkableElements(elements, displayWidth, displayHeight)
        if (markable.isEmpty()) return null

        val bytes = try {
            Base64.decode(screenshotBase64, Base64.DEFAULT)
        } catch (_: Exception) {
            return null
        }

        val opts = BitmapFactory.Options().apply { inMutable = true }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val bitmap = if (decoded.isMutable) {
            decoded
        } else {
            val copy = decoded.copy(Bitmap.Config.ARGB_8888, true)
            decoded.recycle()
            copy ?: return null
        }

        return try {
            drawMarks(bitmap, markable, displayWidth, displayHeight)
            val rgb = ImageUtil.convertToRgb(bitmap)
            val outBytes = ImageUtil.toJpegBytes(rgb, JPEG_QUALITY)
            if (rgb !== bitmap) rgb.recycle()
            Base64.encodeToString(outBytes, Base64.NO_WRAP)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * Draw Set-of-Marks boxes directly onto a mutable [bitmap] in place.
     * Returns true if at least one markable element was drawn.
     */
    fun drawOnBitmap(
        bitmap: Bitmap,
        elements: List<UiElement>,
        displayWidth: Int,
        displayHeight: Int,
    ): Boolean {
        val markable = selectMarkableElements(elements, displayWidth, displayHeight)
        if (markable.isEmpty()) return false
        drawMarks(bitmap, markable, displayWidth, displayHeight)
        return true
    }

    private fun drawMarks(
        bitmap: Bitmap,
        elements: List<UiElement>,
        displayWidth: Int,
        displayHeight: Int,
    ) {
        val canvas = Canvas(bitmap)
        val scaleX = bitmap.width.toFloat() / displayWidth.coerceAtLeast(1)
        val scaleY = bitmap.height.toFloat() / displayHeight.coerceAtLeast(1)
        val minDim = min(bitmap.width, bitmap.height).toFloat()

        val strokeWidth = max(2f, minDim * 0.0028f)
        val textSize = max(16f, minDim * 0.022f)
        val padH = textSize * 0.28f
        val padV = textSize * 0.16f
        val centerRadius = max(3f, minDim * 0.004f)

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val textBounds = Rect()
        for ((index, el) in elements.withIndex()) {
            val color = PALETTE[index % PALETTE.size]
            boxPaint.color = color
            fillPaint.color = color

            val left = (el.bounds.left * scaleX).coerceIn(0f, bitmap.width.toFloat())
            val top = (el.bounds.top * scaleY).coerceIn(0f, bitmap.height.toFloat())
            val right = (el.bounds.right * scaleX).coerceIn(0f, bitmap.width.toFloat())
            val bottom = (el.bounds.bottom * scaleY).coerceIn(0f, bitmap.height.toFloat())

            // Bounding box
            canvas.drawRect(left, top, right, bottom, boxPaint)

            // Center dot
            val cx = (el.centerX * scaleX).coerceIn(0f, bitmap.width.toFloat())
            val cy = (el.centerY * scaleY).coerceIn(0f, bitmap.height.toFloat())
            canvas.drawCircle(cx, cy, centerRadius, fillPaint)

            // Numbered badge [id]
            val label = el.id.toString()
            textPaint.getTextBounds(label, 0, label.length, textBounds)
            val badgeW = textPaint.measureText(label) + padH * 2f
            val badgeH = textBounds.height() + padV * 2f

            val badgeLeft = left.coerceIn(0f, max(0f, bitmap.width - badgeW))
            val badgeTop = top.coerceIn(0f, max(0f, bitmap.height - badgeH))
            val badgeRect = RectF(badgeLeft, badgeTop, badgeLeft + badgeW, badgeTop + badgeH)
            canvas.drawRoundRect(badgeRect, 4f, 4f, fillPaint)

            val baseline = badgeTop + padV - textBounds.top
            canvas.drawText(label, badgeLeft + padH, baseline, textPaint)
        }
    }

    private fun iou(a: UiBounds, b: UiBounds): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        if (interRight <= interLeft || interBottom <= interTop) return 0f
        val interArea = (interRight - interLeft).toFloat() * (interBottom - interTop).toFloat()
        val areaA = a.width.toFloat() * a.height.toFloat()
        val areaB = b.width.toFloat() * b.height.toFloat()
        val union = areaA + areaB - interArea
        return if (union <= 0f) 0f else interArea / union
    }
}
