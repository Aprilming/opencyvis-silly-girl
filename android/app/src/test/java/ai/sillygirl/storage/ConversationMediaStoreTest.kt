package ai.sillygirl.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationMediaStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @After
    fun cleanup() {
        ConversationMediaStore.clearAll(context)
    }

    @Test
    fun `saves a screenshot and reports storage usage`() {
        val path = ConversationMediaStore.saveStepScreenshot(
            context, conversationId = 7L, step = 3, bytes = byteArrayOf(1, 2, 3, 4)
        )

        assertNotNull(path)
        assertTrue(File(path!!).isFile)
        val usage = ConversationMediaStore.usage(context)
        assertEquals(1, usage.count)
        assertEquals(4L, usage.bytes)
    }

    @Test
    fun `deleting a conversation removes only its own files`() {
        val first = ConversationMediaStore.saveStepScreenshot(context, 1L, 1, byteArrayOf(1))
        val second = ConversationMediaStore.saveStepScreenshot(context, 2L, 1, byteArrayOf(2))
        assertNotNull(first)
        assertNotNull(second)

        ConversationMediaStore.deleteConversation(context, 1L)

        assertTrue(File(first!!).exists().not())
        assertTrue(File(second!!).isFile)
        assertEquals(1, ConversationMediaStore.usage(context).count)
    }

    @Test
    fun `clearAll empties the media directory`() {
        ConversationMediaStore.saveStepScreenshot(context, 1L, 1, byteArrayOf(1))
        ConversationMediaStore.saveStepScreenshot(context, 2L, 1, byteArrayOf(2))

        val cleared = ConversationMediaStore.clearAll(context)

        assertEquals(2, cleared.count)
        assertEquals(0, ConversationMediaStore.usage(context).count)
    }
}
