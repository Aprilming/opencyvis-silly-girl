package ai.sillygirl.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface LlmUsageDao {
    @Insert
    suspend fun insert(record: LlmUsageRecordEntity): Long

    @Query(
        "SELECT * FROM llm_usage_records " +
            "WHERE timestamp >= :startMs AND timestamp <= :endMs " +
            "ORDER BY timestamp DESC"
    )
    suspend fun getRecordsInRange(startMs: Long, endMs: Long): List<LlmUsageRecordEntity>

    @Query("SELECT * FROM llm_usage_records ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<LlmUsageRecordEntity>

    @Query("DELETE FROM llm_usage_records WHERE timestamp < :beforeMs")
    suspend fun deleteOlderThan(beforeMs: Long): Int
}
