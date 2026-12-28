package ai.sillygirl.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LlmUsageDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: LlmUsageDao

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.llmUsageDao()
    }

    @After
    fun teardown() {
        db.close()
    }

    private fun record(
        timestamp: Long,
        model: String = "deepseek-chat",
        cost: Double? = 0.02,
    ) = LlmUsageRecordEntity(
        timestamp = timestamp,
        conversationId = 7L,
        provider = "deepseek",
        baseUrl = "https://api.deepseek.com",
        model = model,
        promptTokens = 1200,
        cachedTokens = 200,
        completionTokens = 150,
        reasoningTokens = 30,
        estimatedCostCny = cost,
        currency = "CNY",
    )

    @Test
    fun `insert and query records within range`() = runBlocking {
        dao.insert(record(1000))
        dao.insert(record(2000, model = "unknown-model", cost = null))
        dao.insert(record(3000))

        val range = dao.getRecordsInRange(1000, 2000)
        assertEquals(2, range.size)
        assertEquals(2000L, range.first().timestamp)
        assertEquals("unknown-model", range.first().model)
        assertNull(range.first().estimatedCostCny)
        assertEquals(7L, range.first().conversationId)

        val all = dao.getRecent(10)
        assertEquals(3, all.size)
        assertTrue(dao.deleteOlderThan(2000) >= 1)
    }
}
