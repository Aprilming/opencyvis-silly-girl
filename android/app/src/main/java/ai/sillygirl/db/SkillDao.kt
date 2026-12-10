package ai.sillygirl.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface SkillDao {
    @Query("SELECT * FROM skills ORDER BY updatedAt DESC")
    fun getAll(): List<SkillEntity>

    @Query(
        """
        SELECT * FROM skills
        WHERE enabled = 1
        ORDER BY useCount DESC, updatedAt DESC
        """
    )
    fun getEnabled(): List<SkillEntity>

    @Query(
        """
        SELECT * FROM skills
        WHERE name LIKE '%' || :query || '%'
           OR description LIKE '%' || :query || '%'
        ORDER BY updatedAt DESC
        """
    )
    fun search(query: String): List<SkillEntity>

    @Query("SELECT * FROM skills WHERE id = :id LIMIT 1")
    fun getById(id: String): SkillEntity?

    @Query("SELECT * FROM skills WHERE name = :name COLLATE NOCASE LIMIT 1")
    fun getByName(name: String): SkillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(skill: SkillEntity)

    @Query("UPDATE skills SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    fun setEnabled(id: String, enabled: Boolean, updatedAt: Long): Int

    @Query(
        """
        UPDATE skills
        SET useCount = useCount + 1,
            lastUsedAt = :usedAt,
            updatedAt = :usedAt
        WHERE id = :id
        """
    )
    fun incrementUse(id: String, usedAt: Long): Int

    @Query("DELETE FROM skills WHERE id = :id")
    fun delete(id: String): Int
}
