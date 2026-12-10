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
import kotlin.math.max
import kotlin.math.min

/**
 * Draws a pixel-coordinate grid, edge rulers, and intersection `x,y` labels
 * onto virtual-display screenshots so vision-language models can read exact
 * virtual-display coordinates for `tap(x, y)` even when no UI tree is available.
 */
object CoordinateGridAnnotator {

    private const val JPEG_QUALITY = 88

    data class GridSpec(
        val minorStep: Int,
        val majorStep: Int,
    )

    /**
     * Pick clean round grid intervals in virtual-display pixels based on the
     * shorter display dimension so the grid stays readable at any resolution.
     */
    fun computeGridSpec(displayWidth: Int, displayHeight: Int): GridSpec {
        val minDim = min(displayWidth, displayHeight)
        return when {
            minDim <= 0 -> GridSpec(minorStep = 100, majorStep = 200)
            minDim <= 480 -> GridSpec(minorStep = 50, majorStep = 100)
            minDim <= 1400 -> GridSpec(minorStep = 100, majorStep = 200)
            else -> GridSpec(minorStep = 150, majorStep = 300)
        }
    }

    /**
     * Draw coordinate gridlines, edge ticks, and major intersection `x,y`
     * labels onto [screenshotBase64]. Returns null if decoding fails or
     * [displayWidth]/[displayHeight] are non-positive.
     */
    fun annotateBase64(
        screenshotBase64: String,
        displayWidth: Int,
        displayHeight: Int,
    ): String? {
        if (displayWidth <= 0 || displayHeight <= 0) return null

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
            drawGrid(bitmap, displayWidth, displayHeight)
            val rgb = ImageUtil.convertToRgb(bitmap)
            val outBytes = ImageUtil.toJpegBytes(rgb, JPEG_QUALITY)
            if (rgb !== bitmap) rgb.recycle()
            Base64.encodeToString(outBytes, Base64.NO_WRAP)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * Draw coordinate gridlines directly onto a mutable [bitmap] in place.
     * Avoids redundant JPEG decode/encode round-trips when chaining annotators.
     */
    fun drawOnBitmap(
        bitmap: Bitmap,
        displayWidth: Int,
        displayHeight: Int,
    ): Boolean {
        if (displayWidth <= 0 || displayHeight <= 0) return false
        drawGrid(bitmap, displayWidth, displayHeight)
        return true
    }

    private fun drawGrid(
        bitmap: Bitmap,
        displayWidth: Int,
        displayHeight: Int,
    ) {
        val canvas = Canvas(bitmap)
        val scaleX = bitmap.width.toFloat() / displayWidth.coerceAtLeast(1)
        val scaleY = bitmap.height.toFloat() / displayHeight.coerceAtLeast(1)
        val minDim = min(bitmap.width, bitmap.height).toFloat()
        val spec = computeGridSpec(displayWidth, displayHeight)

        val minorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(55, 0, 229, 255)
            strokeWidth = max(1f, minDim * 0.0012f)
        }
        val majorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(115, 0, 229, 255)
            strokeWidth = max(1.5f, minDim * 0.0018f)
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(210, 0, 229, 255)
        }
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(155, 15, 23, 42)
        }
        val textSize = max(12f, minDim * 0.016f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(224, 247, 250)
            this.textSize = textSize
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }

        val padH = textSize * 0.24f
        val padV = textSize * 0.14f
        val dotRadius = max(2.5f, minDim * 0.0032f)
        val textBounds = Rect()

        // Vertical lines (x)
        var x = spec.minorStep
        while (x < displayWidth) {
            val px = x * scaleX
            val isMajor = x % spec.majorStep == 0
            canvas.drawLine(px, 0f, px, bitmap.height.toFloat(), if (isMajor) majorPaint else minorPaint)
            if (isMajor) {
                drawPillLabel(
                    canvas = canvas,
                    label = x.toString(),
                    anchorX = px + 2f,
                    anchorY = 2f,
                    bitmapWidth = bitmap.width,
                    bitmapHeight = bitmap.height,
                    padH = padH,
                    padV = padV,
                    textBounds = textBounds,
                    pillPaint = pillPaint,
                    textPaint = textPaint,
                )
            }
            x += spec.minorStep
        }

        // Horizontal lines (y)
        var y = spec.minorStep
        while (y < displayHeight) {
            val py = y * scaleY
            val isMajor = y % spec.majorStep == 0
            canvas.drawLine(0f, py, bitmap.width.toFloat(), py, if (isMajor) majorPaint else minorPaint)
            if (isMajor) {
                drawPillLabel(
                    canvas = canvas,
                    label = y.toString(),
                    anchorX = 2f,
                    anchorY = py + 2f,
                    bitmapWidth = bitmap.width,
                    bitmapHeight = bitmap.height,
                    padH = padH,
                    padV = padV,
                    textBounds = textBounds,
                    pillPaint = pillPaint,
                    textPaint = textPaint,
                )
            }
            y += spec.minorStep
        }

        // Major intersection dots and compact `x,y` labels
        var mx = spec.majorStep
        while (mx < displayWidth) {
            val px = mx * scaleX
            var my = spec.majorStep
            while (my < displayHeight) {
                val py = my * scaleY
                canvas.drawCircle(px, py, dotRadius, dotPaint)
                drawPillLabel(
                    canvas = canvas,
                    label = "$mx,$my",
                    anchorX = px + dotRadius + 2f,
                    anchorY = py + dotRadius + 2f,
                    bitmapWidth = bitmap.width,
                    bitmapHeight = bitmap.height,
                    padH = padH,
                    padV = padV,
                    textBounds = textBounds,
                    pillPaint = pillPaint,
                    textPaint = textPaint,
                )
                my += spec.majorStep
            }
            mx += spec.majorStep
        }
    }

    private fun drawPillLabel(
        canvas: Canvas,
        label: String,
        anchorX: Float,
        anchorY: Float,
        bitmapWidth: Int,
        bitmapHeight: Int,
        padH: Float,
        padV: Float,
        textBounds: Rect,
        pillPaint: Paint,
        textPaint: Paint,
    ) {
        textPaint.getTextBounds(label, 0, label.length, textBounds)
        val badgeW = textPaint.measureText(label) + padH * 2f
        val badgeH = textBounds.height() + padV * 2f
        val left = anchorX.coerceIn(0f, max(0f, bitmapWidth - badgeW))
        val top = anchorY.coerceIn(0f, max(0f, bitmapHeight - badgeH))
        val rect = RectF(left, top, left + badgeW, top + badgeH)
        canvas.drawRoundRect(rect, 3f, 3f, pillPaint)
        val baseline = top + padV - textBounds.top
        canvas.drawText(label, left + padH, baseline, textPaint)
    }
}
