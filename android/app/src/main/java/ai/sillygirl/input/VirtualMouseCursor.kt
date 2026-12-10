package ai.sillygirl.input

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import ai.sillygirl.capture.ImageUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.min

/**
 * Tracks a virtual mouse pointer for the virtual display.
 *
 * The pointer is a visual aid: it marks where the agent's most recent
 * tap / long-press / gesture ended so the next screenshot shows the exact
 * action point. It is drawn as an overlay — it is not part of the app UI
 * and it does not change how input is injected (touch injection is kept
 * because it is far more reliable across Android apps).
 *
 * [state] is process-local, so [ai.sillygirl.ui.ViewActivity] can render the
 * same pointer over the SurfaceView while the engine renders it into the
 * screenshots sent to the model.
 */
object VirtualMouseCursor {

    private const val TAG = "VirtualMouseCursor"
    private const val JPEG_QUALITY = 90

    data class State(
        val visible: Boolean = false,
        val displayId: Int = -1,
        val x: Int = 0,
        val y: Int = 0,
        val displayWidth: Int = 0,
        val displayHeight: Int = 0,
        val lastAction: String = "",
        val lastActionAtMs: Long = 0L,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Hide the pointer and forget the previous position. */
    fun reset() {
        _state.value = State()
    }

    /** Hide the pointer but keep its last position (e.g. after opening a new app). */
    fun hide() {
        val current = _state.value
        if (current.visible) {
            _state.value = current.copy(visible = false)
        }
    }

    /**
     * Move the pointer to [x], [y] in virtual-display pixels.
     * Coordinates are clamped to the display bounds.
     */
    fun moveTo(
        displayId: Int,
        x: Int,
        y: Int,
        displayWidth: Int,
        displayHeight: Int,
        action: String = "",
    ) {
        if (displayWidth <= 0 || displayHeight <= 0) return
        _state.value = State(
            visible = true,
            displayId = displayId,
            x = x.coerceIn(0, displayWidth - 1),
            y = y.coerceIn(0, displayHeight - 1),
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            lastAction = action,
            lastActionAtMs = SystemClock.uptimeMillis(),
        )
    }

    /**
     * Draw the pointer into a virtual-display frame.
     * [bitmap] may be scaled relative to the display; coordinates are mapped
     * by its dimensions so both full-resolution and downscaled captures work.
     */
    fun draw(bitmap: Bitmap) {
        draw(bitmap, _state.value)
    }

    private fun draw(bitmap: Bitmap, cursor: State) {
        if (!cursor.visible) return
        if (cursor.displayWidth <= 0 || cursor.displayHeight <= 0) return
        if (bitmap.width <= 0 || bitmap.height <= 0) return

        val canvas = Canvas(bitmap)
        val x = cursor.x.toFloat() * bitmap.width / cursor.displayWidth
        val y = cursor.y.toFloat() * bitmap.height / cursor.displayHeight
        drawArrow(canvas, x, y, cursorSize(bitmap.width, bitmap.height))
    }

    /**
     * Draw the pointer directly onto a mutable [bitmap] if it is currently
     * visible on [displayId]. Returns true when drawn.
     */
    fun drawOnBitmap(bitmap: Bitmap, displayId: Int): Boolean {
        val cursor = _state.value
        if (!cursor.visible || cursor.displayId != displayId) return false
        draw(bitmap, cursor)
        return true
    }

    /**
     * Draw the pointer onto a JPEG screenshot of [displayId] and return the
     * re-encoded image. Returns null when the pointer is hidden, belongs to a
     * different display, or the image cannot be decoded/encoded.
     */
    fun annotateJpegBase64(base64: String, displayId: Int): String? {
        val cursor = _state.value
        if (!cursor.visible || cursor.displayId != displayId) return null

        val bytes = try {
            Base64.decode(base64, Base64.DEFAULT)
        } catch (_: Exception) {
            return null
        }
        val opts = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Exception) {
            null
        } ?: return null
        val bitmap = if (decoded.isMutable) {
            decoded
        } else {
            val copy = decoded.copy(Bitmap.Config.ARGB_8888, true)
            decoded.recycle()
            copy
        } ?: return null

        return try {
            draw(bitmap, cursor)
            val rgb = ImageUtil.convertToRgb(bitmap)
            try {
                ImageUtil.toJpegBase64(rgb, JPEG_QUALITY)
            } finally {
                if (rgb !== bitmap) rgb.recycle()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to draw cursor on screenshot", e)
            null
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * Draw the classic arrow pointer with its tip at ([tipX], [tipY]).
     * Shared by screenshot rendering and the live ViewActivity overlay.
     */
    fun drawArrow(canvas: Canvas, tipX: Float, tipY: Float, size: Float) {
        if (size <= 0f) return
        val width = size * 0.78f
        val path = Path().apply {
            moveTo(tipX, tipY)
            lineTo(tipX, tipY + size * 0.78f)
            lineTo(tipX + width * 0.30f, tipY + size * 0.61f)
            lineTo(tipX + width * 0.46f, tipY + size * 0.96f)
            lineTo(tipX + width * 0.64f, tipY + size * 0.89f)
            lineTo(tipX + width * 0.44f, tipY + size * 0.55f)
            lineTo(tipX + width, tipY + size * 0.55f)
            close()
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            strokeWidth = max(1.5f, size * 0.09f)
            color = Color.rgb(24, 24, 24)
        }
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(55, 0, 0, 0)
        }

        canvas.save()
        canvas.translate(size * 0.04f, size * 0.04f)
        canvas.drawPath(path, shadowPaint)
        canvas.restore()
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, outlinePaint)
    }

    /** Pointer size in pixels for a frame/view with the given dimensions. */
    fun cursorSize(width: Int, height: Int): Float {
        return (min(width, height) * 0.06f).coerceIn(22f, 80f)
    }
}
