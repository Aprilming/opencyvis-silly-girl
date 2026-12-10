package ai.sillygirl.ui

import android.content.Context
import android.text.InputType
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText

/**
 * Visually transparent [EditText] proxy used by [ViewActivity] in TAKEOVER mode
 * to host Android's own soft keyboard on Display 0 and forward committed text
 * and editing keys to the virtual display.
 *
 * Unlike a naive TextWatcher that clears the Editable on every keystroke (which
 * breaks Chinese Pinyin / CJK IME composition), this view wraps the standard
 * [InputConnection] so composing text stays intact inside the IME until the
 * user commits a candidate, and only forwards committed text or non-composing
 * delete/enter actions.
 */
class TakeoverKeyboardProxyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.editTextStyle,
) : EditText(context, attrs, defStyleAttr) {

    var onCommitText: ((String) -> Unit)? = null
    var onDeleteBackward: ((Int) -> Unit)? = null
    var onForwardKeyEvent: ((KeyEvent) -> Unit)? = null
    var onEnterAction: (() -> Unit)? = null

    private var clearingBuffer = false

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isCursorVisible = false
        background = null
    }

    /** Returns true while the IME has an active composing span (e.g. Pinyin input). */
    fun hasActiveComposingText(): Boolean {
        val content = text ?: return false
        return BaseInputConnection.getComposingSpanStart(content) >= 0 &&
            BaseInputConnection.getComposingSpanEnd(content) >= 0
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_ACTION_NONE

        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return ProxyInputConnection(base)
    }

    private fun clearCommittedBufferIfIdle() {
        val editable = text ?: return
        if (editable.isEmpty() || hasActiveComposingText() || clearingBuffer) return
        clearingBuffer = true
        try {
            editable.clear()
        } finally {
            clearingBuffer = false
        }
    }

    private inner class ProxyInputConnection(
        target: InputConnection,
    ) : InputConnectionWrapper(target, true) {

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val committed = text?.toString().orEmpty()
            val result = super.commitText(text, newCursorPosition)
            if (committed.isNotEmpty()) {
                onCommitText?.invoke(committed)
            }
            clearCommittedBufferIfIdle()
            return result
        }

        override fun finishComposingText(): Boolean {
            val hadComposing = hasActiveComposingText()
            val result = super.finishComposingText()
            val remaining = this@TakeoverKeyboardProxyView.text?.toString().orEmpty()
            if (hadComposing && remaining.isNotEmpty()) {
                onCommitText?.invoke(remaining)
            }
            clearCommittedBufferIfIdle()
            return result
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (!hasActiveComposingText() && beforeLength > 0 && (text?.length ?: 0) == 0) {
                onDeleteBackward?.invoke(beforeLength)
                return true
            }
            val hadComposing = hasActiveComposingText()
            val lengthBefore = text?.length ?: 0
            val result = super.deleteSurroundingText(beforeLength, afterLength)
            if (!hadComposing && beforeLength > 0 && lengthBefore == 0) {
                onDeleteBackward?.invoke(beforeLength)
            }
            clearCommittedBufferIfIdle()
            return result
        }

        override fun sendKeyEvent(event: KeyEvent?): Boolean {
            event ?: return false
            if (hasActiveComposingText()) {
                return super.sendKeyEvent(event)
            }
            if (event.keyCode == KeyEvent.KEYCODE_DEL ||
                event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL ||
                event.keyCode == KeyEvent.KEYCODE_ENTER ||
                event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            ) {
                onForwardKeyEvent?.invoke(event)
                return true
            }
            return super.sendKeyEvent(event)
        }

        override fun performEditorAction(editorAction: Int): Boolean {
            onEnterAction?.invoke()
            return true
        }
    }
}
