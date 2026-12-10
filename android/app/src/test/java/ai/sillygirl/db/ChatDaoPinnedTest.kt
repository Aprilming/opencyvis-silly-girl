package ai.sillygirl.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatDaoPinnedTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: ChatDao

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.chatDao()
    }

    @After
    fun teardown() {
        db.close()
    }

    private fun conversation(
        title: String,
        updatedAt: Long,
        pinned: Boolean = false,
    ) = ConversationEntity(
        title = title,
        status = "completed",
        createdAt = updatedAt,
        updatedAt = updatedAt,
        pinned = pinned,
    )

    @Test
    fun `pinned conversations sort above the updatedAt order`() = runBlocking {
        val now = 1_700_000_000_000L
        dao.insertConversation(conversation("recent", now))
        dao.insertConversation(conversation("older", now - 2_000))
        dao.insertConversation(conversation("pinned old", now - 5_000, pinned = true))

        val titles = dao.getAllConversations().map { it.title }

        assertEquals(listOf("pinned old", "recent", "older"), titles)
    }

    @Test
    fun `setPinned moves a conversation to the top without touching updatedAt`() = runBlocking {
        val now = 1_700_000_000_000L
        val id = dao.insertConversation(conversation("target", now - 10_000))
        dao.insertConversation(conversation("recent", now))

        dao.setPinned(id, true)

        val all = dao.getAllConversations()
        assertEquals("target", all.first().title)
        assertTrue(all.first().pinned)
        assertEquals(now - 10_000, all.first().updatedAt)

        dao.setPinned(id, false)
        val afterUnpin = dao.getAllConversations().map { it.title }
        assertEquals(listOf("recent", "target"), afterUnpin)
    }

    @Test
    fun `getRecentConversations also honours pinned order`() = runBlocking {
        val now = 1_700_000_000_000L
        dao.insertConversation(conversation("recent", now))
        dao.insertConversation(conversation("pinned", now - 1_000, pinned = true))
        dao.insertConversation(conversation("oldest", now - 2_000))

        val titles = dao.getRecentConversations(2).map { it.title }

        assertEquals(listOf("pinned", "recent"), titles)
    }
}
