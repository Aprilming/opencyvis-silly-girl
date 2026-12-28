package ai.sillygirl.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LlmUsageMigrationTest {

    private data class ColumnSpec(
        val type: String,
        val notNull: Boolean,
        val primaryKey: Boolean,
    )

    private val expectedColumns = mapOf(
        "id" to ColumnSpec("INTEGER", notNull = true, primaryKey = true),
        "timestamp" to ColumnSpec("INTEGER", notNull = true, primaryKey = false),
        "conversationId" to ColumnSpec("INTEGER", notNull = false, primaryKey = false),
        "provider" to ColumnSpec("TEXT", notNull = true, primaryKey = false),
        "baseUrl" to ColumnSpec("TEXT", notNull = true, primaryKey = false),
        "model" to ColumnSpec("TEXT", notNull = true, primaryKey = false),
        "promptTokens" to ColumnSpec("INTEGER", notNull = true, primaryKey = false),
        "cachedTokens" to ColumnSpec("INTEGER", notNull = true, primaryKey = false),
        "completionTokens" to ColumnSpec("INTEGER", notNull = true, primaryKey = false),
        "reasoningTokens" to ColumnSpec("INTEGER", notNull = true, primaryKey = false),
        "estimatedCostCny" to ColumnSpec("REAL", notNull = false, primaryKey = false),
        "currency" to ColumnSpec("TEXT", notNull = true, primaryKey = false),
    )

    @Test
    fun `MIGRATION_12_13 creates llm_usage_records table and timestamp index`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "migration_12_13_test.db"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE placeholder (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL)"
                        )
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                })
                .build()
        )

        val db = helper.writableDatabase
        AppDatabase.MIGRATION_12_13.migrate(db)

        val actualColumns = linkedMapOf<String, ColumnSpec>()
        db.query("PRAGMA table_info(llm_usage_records)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            val typeIndex = cursor.getColumnIndex("type")
            val notNullIndex = cursor.getColumnIndex("notnull")
            val pkIndex = cursor.getColumnIndex("pk")
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIndex)
                actualColumns[name] = ColumnSpec(
                    type = cursor.getString(typeIndex),
                    notNull = cursor.getInt(notNullIndex) != 0,
                    primaryKey = cursor.getInt(pkIndex) != 0,
                )
            }
        }
        assertEquals(expectedColumns, actualColumns)

        var indexFound = false
        db.query("PRAGMA index_list(llm_usage_records)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == "index_llm_usage_records_timestamp") {
                    indexFound = true
                }
            }
        }
        assertTrue(indexFound)

        db.execSQL(
            """
            INSERT INTO llm_usage_records
                (timestamp, conversationId, provider, baseUrl, model,
                 promptTokens, cachedTokens, completionTokens, reasoningTokens,
                 estimatedCostCny, currency)
            VALUES (1000, NULL, 'deepseek', 'https://api.deepseek.com', 'deepseek-chat',
                    100, 20, 30, 5, NULL, 'CNY')
            """.trimIndent()
        )
        db.query("SELECT COUNT(*) FROM llm_usage_records").use { cursor ->
            cursor.moveToFirst()
            assertEquals(1, cursor.getInt(0))
        }
        helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `Room validates migrated v13 schema and llmUsageDao works after v9 to v13 migration`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "migration_9_13_llm_usage_test.db"
        context.deleteDatabase(dbName)

        createV9Database(context, dbName)

        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13
            )
            .allowMainThreadQueries()
            .build()

        try {
            runBlocking {
                val dao = migratedDb.llmUsageDao()
                val firstId = dao.insert(
                    LlmUsageRecordEntity(
                        timestamp = 2000L,
                        conversationId = 1L,
                        provider = "deepseek",
                        baseUrl = "https://api.deepseek.com",
                        model = "deepseek-chat",
                        promptTokens = 120,
                        cachedTokens = 20,
                        completionTokens = 30,
                        reasoningTokens = 5,
                        estimatedCostCny = 0.002,
                        currency = "CNY",
                    )
                )
                val secondId = dao.insert(
                    LlmUsageRecordEntity(
                        timestamp = 4000L,
                        conversationId = null,
                        provider = "openai",
                        baseUrl = "https://api.openai.com/v1",
                        model = "gpt-4o-mini",
                        promptTokens = 300,
                        cachedTokens = 100,
                        completionTokens = 60,
                        reasoningTokens = 0,
                        estimatedCostCny = null,
                        currency = "USD",
                    )
                )
                assertTrue(firstId > 0)
                assertTrue(secondId > 0)

                val inRange = dao.getRecordsInRange(1500L, 3000L)
                assertEquals(1, inRange.size)
                val record = inRange.first()
                assertEquals(firstId, record.id)
                assertEquals(2000L, record.timestamp)
                assertEquals(1L, record.conversationId)
                assertEquals("deepseek", record.provider)
                assertEquals("https://api.deepseek.com", record.baseUrl)
                assertEquals("deepseek-chat", record.model)
                assertEquals(120, record.promptTokens)
                assertEquals(20, record.cachedTokens)
                assertEquals(30, record.completionTokens)
                assertEquals(5, record.reasoningTokens)
                assertEquals(0.002, record.estimatedCostCny!!, 1e-9)
                assertEquals("CNY", record.currency)

                val all = dao.getRecent(10)
                assertEquals(2, all.size)
                assertEquals(secondId, all.first().id)
                assertEquals("USD", all.first().currency)
            }
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    /** Builds a complete v9 schema, mirroring ConversationSourceMigrationTest. */
    private fun createV9Database(context: Context, dbName: String) {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE conversations (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                title TEXT NOT NULL,
                                status TEXT NOT NULL,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL,
                                pinned INTEGER NOT NULL DEFAULT 0,
                                metricsJson TEXT
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE chat_messages (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                conversationId INTEGER NOT NULL,
                                type TEXT NOT NULL,
                                text TEXT NOT NULL,
                                timestamp INTEGER NOT NULL,
                                source TEXT NOT NULL DEFAULT 'local',
                                remoteChatId TEXT,
                                imagePath TEXT,
                                FOREIGN KEY(conversationId) REFERENCES conversations(id) ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            "CREATE INDEX index_chat_messages_conversationId ON chat_messages (conversationId)"
                        )
                        db.execSQL(
                            """
                            CREATE TABLE global_memories (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `key` TEXT NOT NULL,
                                value TEXT NOT NULL,
                                category TEXT NOT NULL,
                                source TEXT NOT NULL,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL,
                                enabled INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            "CREATE UNIQUE INDEX index_global_memories_key ON global_memories (`key`)"
                        )
                        db.execSQL(
                            """
                            CREATE TABLE routines (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                name TEXT NOT NULL,
                                icon TEXT NOT NULL,
                                instruction TEXT NOT NULL,
                                description TEXT,
                                category TEXT NOT NULL,
                                isPinned INTEGER NOT NULL,
                                useCount INTEGER NOT NULL,
                                lastUsedAt INTEGER,
                                createdAt INTEGER NOT NULL,
                                sortOrder INTEGER NOT NULL,
                                scheduleEnabled INTEGER NOT NULL DEFAULT 0,
                                triggerType TEXT,
                                scheduleHour INTEGER,
                                scheduleMinute INTEGER,
                                scheduleRepeatDays TEXT,
                                intervalMinutes INTEGER,
                                intervalStartHour INTEGER,
                                intervalEndHour INTEGER,
                                geoLatitude REAL,
                                geoLongitude REAL,
                                geoRadiusMeters REAL,
                                geoTriggerOnEnter INTEGER,
                                geoLocationName TEXT,
                                lastTriggeredAt INTEGER,
                                nextTriggerAt INTEGER
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE skills (
                                id TEXT NOT NULL,
                                name TEXT NOT NULL,
                                description TEXT NOT NULL,
                                version TEXT NOT NULL,
                                source TEXT NOT NULL,
                                sourceUrl TEXT,
                                enabled INTEGER NOT NULL,
                                useCount INTEGER NOT NULL,
                                lastUsedAt INTEGER,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL,
                                PRIMARY KEY(id)
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX index_skills_name ON skills (name)")
                        db.execSQL(
                            "INSERT INTO conversations (id, title, status, createdAt, updatedAt, pinned) " +
                                "VALUES (1, 'Local chat', 'completed', 100, 100, 0)"
                        )
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()
    }
}
