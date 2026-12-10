package ai.sillygirl.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import ai.sillygirl.input.VirtualMouseCursor

/**
 * Draws the agent's virtual mouse pointer over the virtual-display SurfaceView.
 *
 * This is a display-only overlay: it is not clickable and does not consume
 * touches, so takeover input still reaches the SurfaceView.
 */
class VirtualCursorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var cursor: VirtualMouseCursor.State = VirtualMouseCursor.State()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setCursor(state: VirtualMouseCursor.State) {
        cursor = state
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val state = cursor
        if (!state.visible || state.displayWidth <= 0 || state.displayHeight <= 0) return
        if (width <= 0 || height <= 0) return

        // The VD frame is stretched to the SurfaceView bounds.
        val x = state.x.toFloat() * width / state.displayWidth
        val y = state.y.toFloat() * height / state.displayHeight
        VirtualMouseCursor.drawArrow(
            canvas,
            x,
            y,
            VirtualMouseCursor.cursorSize(width, height),
        )
    }
}
