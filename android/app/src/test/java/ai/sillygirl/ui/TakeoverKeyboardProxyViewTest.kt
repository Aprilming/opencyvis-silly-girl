package ai.sillygirl.ui

import android.content.Context
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TakeoverKeyboardProxyViewTest {

    private fun createView(): TakeoverKeyboardProxyView {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return TakeoverKeyboardProxyView(context)
    }

    @Test
    fun `composing text stays in IME until committed`() {
        val view = createView()
        val committed = mutableListOf<String>()
        view.onCommitText = { committed.add(it) }

        val ic = view.onCreateInputConnection(EditorInfo())
        assertNotNull(ic)

        ic!!.setComposingText("nihao", 1)
        assertTrue(view.hasActiveComposingText())
        assertTrue(committed.isEmpty())

        ic.commitText("你好", 1)
        assertFalse(view.hasActiveComposingText())
        assertEquals(listOf("你好"), committed)
        assertEquals("", view.text.toString())
    }

    @Test
    fun `finishComposingText forwards pending composed text once`() {
        val view = createView()
        val committed = mutableListOf<String>()
        view.onCommitText = { committed.add(it) }

        val ic = view.onCreateInputConnection(EditorInfo())!!
        ic.setComposingText("测试", 1)
        assertTrue(committed.isEmpty())

        ic.finishComposingText()
        assertEquals(listOf("测试"), committed)
        assertEquals("", view.text.toString())

        // Calling finishComposingText again should not duplicate the text
        ic.finishComposingText()
        assertEquals(listOf("测试"), committed)
    }

    @Test
    fun `delete and enter forward when not composing`() {
        val view = createView()
        val deletes = mutableListOf<Int>()
        val forwardedKeys = mutableListOf<Int>()
        var enterCount = 0
        view.onDeleteBackward = { deletes.add(it) }
        view.onForwardKeyEvent = { forwardedKeys.add(it.keyCode) }
        view.onEnterAction = { enterCount++ }

        val ic = view.onCreateInputConnection(EditorInfo())!!
        ic.deleteSurroundingText(1, 0)
        assertEquals(listOf(1), deletes)

        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        assertEquals(listOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_ENTER), forwardedKeys)

        ic.performEditorAction(EditorInfo.IME_ACTION_DONE)
        assertEquals(1, enterCount)
    }
}
