package ai.sillygirl.acp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AcpShowThoughtsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `repository showThoughts defaults to true and persists changes`() {
        val repo = AcpServerRepository(context)
        assertTrue(repo.showThoughts())

        repo.setShowThoughts(false)
        assertFalse(repo.showThoughts())

        repo.setShowThoughts(true)
        assertTrue(repo.showThoughts())
    }

    @Test
    fun `adapter filters thought items when disabled and restores them when enabled`() {
        val store = mutableListOf(
            AcpSessionStore.ChatItem(AcpSessionStore.ChatItem.Type.USER, "hi"),
            AcpSessionStore.ChatItem(AcpSessionStore.ChatItem.Type.THOUGHT, "thinking..."),
            AcpSessionStore.ChatItem(AcpSessionStore.ChatItem.Type.AGENT, "hello"),
        )
        val adapter = AcpChatAdapter(store) {}

        assertEquals(3, adapter.itemCount)

        adapter.setShowThoughts(false)
        assertEquals(2, adapter.itemCount)
        assertEquals(AcpSessionStore.ChatItem.Type.USER.ordinal, adapter.getItemViewType(0))
        assertEquals(AcpSessionStore.ChatItem.Type.AGENT.ordinal, adapter.getItemViewType(1))

        // Streaming a new thought while hidden does not show up, but is kept in store
        val hiddenThought = AcpSessionStore.ChatItem(AcpSessionStore.ChatItem.Type.THOUGHT, "more thoughts")
        store.add(hiddenThought)
        assertFalse(adapter.onItemAdded(hiddenThought))
        assertFalse(adapter.notifyItemUpdated(hiddenThought))
        assertEquals(2, adapter.itemCount)

        // Streaming an agent message while thoughts are hidden still adds and updates cleanly
        val agentReply = AcpSessionStore.ChatItem(AcpSessionStore.ChatItem.Type.AGENT, "part 1")
        store.add(agentReply)
        assertTrue(adapter.onItemAdded(agentReply))
        agentReply.text += " part 2"
        assertTrue(adapter.notifyItemUpdated(agentReply))
        assertEquals(3, adapter.itemCount)

        // Re-enabling thoughts restores all stored thought items in order
        adapter.setShowThoughts(true)
        assertEquals(5, adapter.itemCount)
    }
}
