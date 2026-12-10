package ai.sillygirl.terminal

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import ai.sillygirl.terminal.emulator.CursorShape
import ai.sillygirl.terminal.emulator.TerminalCell
import ai.sillygirl.terminal.emulator.TerminalColor
import ai.sillygirl.terminal.emulator.TerminalEmulator
import ai.sillygirl.terminal.emulator.TerminalPalette
import ai.sillygirl.terminal.emulator.TextAttributes

/**
 * Canvas terminal renderer for the Linux sandbox.
 *
 * Draws the [TerminalEmulator] cell grid with a monospace paint, supports
 * scrollback via vertical drag, tap-to-focus and a blinking cursor. The
 * emulator itself is a direct port of OpenMinis's ANSI state machine.
 */
class TerminalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    val emulator = TerminalEmulator()

    var onResize: ((cols: Int, rows: Int) -> Unit)? = null
    var onTap: (() -> Unit)? = null

    private val textPaint = Paint().apply {
        typeface = Typeface.MONOSPACE
        textSize = 13f * resources.displayMetrics.scaledDensity
        isAntiAlias = true
        isSubpixelText = true
    }
    private val bgPaint = Paint().apply { style = Paint.Style.FILL }

    private var cellWidth = 1f
    private var cellHeight = 1f
    private var baselineOffset = 0f

    private var cursorVisible = true
    private val cursorBlink = object : Runnable {
        override fun run() {
            cursorVisible = !cursorVisible
            invalidate()
            postDelayed(this, 500)
        }
    }

    private var lastTouchY = 0f
    private var scrollAccum = 0f
    private var dragged = false
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(TerminalPalette.defaultBackground)
        emulator.onUpdate = { postInvalidateOnAnimation() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(cursorBlink, 500)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(cursorBlink)
        emulator.onUpdate = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val metrics = textPaint.fontMetrics
        cellHeight = (metrics.bottom - metrics.top).coerceAtLeast(1f)
        baselineOffset = -metrics.top
        cellWidth = textPaint.measureText("M").coerceAtLeast(1f)
        val cols = (w / cellWidth).toInt().coerceAtLeast(1)
        val rows = (h / cellHeight).toInt().coerceAtLeast(1)
        emulator.resize(cols, rows)
        onResize?.invoke(cols, rows)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cols = emulator.cols
        val rows = emulator.rows
        val lines = emulator.visibleLines()

        for (r in 0 until rows) {
            val row = lines.getOrNull(r) ?: continue
            val y = r * cellHeight
            for (c in 0 until cols) {
                val cell = row.getOrNull(c) ?: TerminalCell.BLANK
                if (cell.isWideTrailer) continue
                val attrs = cell.attributes
                val inverse = attrs.has(TextAttributes.INVERSE)
                val fgColor = TerminalPalette.resolve(
                    if (inverse) cell.background else cell.foreground,
                    isForeground = true,
                    bold = attrs.has(TextAttributes.BOLD),
                )
                val bgColor = TerminalPalette.resolve(
                    if (inverse) cell.foreground else cell.background,
                    isForeground = false,
                )

                if (bgColor != TerminalPalette.defaultBackground) {
                    bgPaint.color = bgColor
                    canvas.drawRect(
                        c * cellWidth,
                        y,
                        (c + cell.width.coerceAtLeast(1)) * cellWidth,
                        y + cellHeight,
                        bgPaint,
                    )
                }

                if (cell.char != ' '.code && !attrs.has(TextAttributes.HIDDEN)) {
                    textPaint.color = if (attrs.has(TextAttributes.DIM)) {
                        (fgColor and 0x00FFFFFF) or 0x99000000.toInt()
                    } else fgColor
                    textPaint.isFakeBoldText = attrs.has(TextAttributes.BOLD)
                    textPaint.isUnderlineText = attrs.has(TextAttributes.UNDERLINE)
                    textPaint.isStrikeThruText = attrs.has(TextAttributes.STRIKETHROUGH)
                    canvas.drawText(
                        String(Character.toChars(cell.char)),
                        c * cellWidth,
                        y + baselineOffset,
                        textPaint,
                    )
                    textPaint.isFakeBoldText = false
                    textPaint.isUnderlineText = false
                    textPaint.isStrikeThruText = false
                }
            }
        }

        // Cursor at the live tail (not while viewing scrollback).
        if (emulator.cursorVisible && emulator.scrollOffset == 0 && cursorVisible) {
            val (cursorCol, cursorRow) = emulator.cursorPos()
            if (cursorRow in 0 until rows && cursorCol in 0 until cols) {
                val x = cursorCol * cellWidth
                val y = cursorRow * cellHeight
                bgPaint.color = TerminalPalette.defaultForeground
                when (emulator.cursorShape) {
                    CursorShape.BLOCK -> {
                        canvas.drawRect(x, y, x + cellWidth, y + cellHeight, bgPaint)
                        val bg = lines.getOrNull(cursorRow)?.getOrNull(cursorCol)
                        if (bg != null && bg.char != ' '.code) {
                            textPaint.color = TerminalPalette.defaultBackground
                            textPaint.isFakeBoldText = false
                            textPaint.isUnderlineText = false
                            canvas.drawText(
                                String(Character.toChars(bg.char)),
                                x,
                                y + baselineOffset,
                                textPaint,
                            )
                        }
                    }
                    CursorShape.UNDERLINE -> canvas.drawRect(
                        x, y + cellHeight - cellHeight * 0.12f, x + cellWidth, y + cellHeight, bgPaint,
                    )
                    CursorShape.BAR -> canvas.drawRect(
                        x, y, x + cellWidth * 0.12f, y + cellHeight, bgPaint,
                    )
                }
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchY = event.y
                scrollAccum = 0f
                dragged = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - lastTouchY
                lastTouchY = event.y
                if (kotlin.math.abs(dy) > 0) {
                    scrollAccum += dy
                    val rows = (scrollAccum / cellHeight).toInt()
                    if (rows != 0) {
                        dragged = true
                        val max = emulator.activeBuffer.scrollback.size
                        emulator.scrollOffset = (emulator.scrollOffset + rows).coerceIn(0, max)
                        scrollAccum -= rows * cellHeight
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragged) {
                    requestFocus()
                    onTap?.invoke()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
