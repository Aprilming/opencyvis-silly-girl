package ai.sillygirl.db

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface GlobalMemoryStore {
    suspend fun getAll(): List<GlobalMemoryEntity>
    suspend fun getEnabled(): List<GlobalMemoryEntity>
    suspend fun search(query: String): List<GlobalMemoryEntity>
    suspend fun getById(id: Long): GlobalMemoryEntity?
    suspend fun getByKey(key: String): GlobalMemoryEntity?
    suspend fun upsert(
        key: String,
        value: String,
        category: String = "",
        source: String = GlobalMemoryEntity.SOURCE_USER
    ): Long
    suspend fun update(memory: GlobalMemoryEntity)
    suspend fun setEnabled(id: Long, enabled: Boolean): Int
    suspend fun delete(id: Long): Int
}

class GlobalMemoryRepository(context: Context) : GlobalMemoryStore {
    private val dao = AppDatabase.getInstance(context).globalMemoryDao()

    override suspend fun upsert(
        key: String,
        value: String,
        category: String,
        source: String
    ): Long = withContext(Dispatchers.IO) {
        val trimmedKey = key.trim()
        val trimmedValue = value.trim()
        val now = System.currentTimeMillis()
        val updated = dao.updateByKey(
            key = trimmedKey,
            value = trimmedValue,
            category = category.trim(),
            source = source,
            updatedAt = now
        )
        if (updated > 0) {
            dao.getByKey(trimmedKey)?.id ?: 0L
        } else {
            dao.insert(
                GlobalMemoryEntity(
                    key = trimmedKey,
                    value = trimmedValue,
                    category = category.trim(),
                    source = source,
                    createdAt = now,
                    updatedAt = now,
                    enabled = true
                )
            )
        }
    }

    override suspend fun update(memory: GlobalMemoryEntity) = withContext(Dispatchers.IO) {
        dao.update(memory.copy(updatedAt = System.currentTimeMillis()))
    }

    /**
     * Persist a memory produced by the automatic conversation extractor.
     *
     * Unlike [upsert], this is deliberately conservative:
     *  - user-authored entries are authoritative and are never overwritten;
     *  - an identical value already stored under any key is treated as a duplicate;
     *  - an unchanged value does not bump the row.
     *
     * @return true when a row was inserted or meaningfully updated.
     */
    suspend fun upsertExtracted(
        key: String,
        value: String,
        category: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        val trimmedKey = key.trim()
        val trimmedValue = value.trim()
        if (trimmedKey.isEmpty() || trimmedValue.isEmpty()) return@withContext false

        val now = System.currentTimeMillis()
        val existing = dao.getByKey(trimmedKey)
        if (existing != null) {
            // User-curated or explicitly disabled memories are authoritative;
            // never silently overwrite or re-enable them.
            if (existing.source == GlobalMemoryEntity.SOURCE_USER) return@withContext false
            if (!existing.enabled) return@withContext false
            if (existing.value.trim().equals(trimmedValue, ignoreCase = true)) {
                return@withContext false
            }
            return@withContext dao.updateByKey(
                key = trimmedKey,
                value = trimmedValue,
                category = category.trim(),
                source = GlobalMemoryEntity.SOURCE_AUTO,
                updatedAt = now
            ) > 0
        }

        // Same content may already live under a different key (possibly one the
        // user disabled); don't resurrect it or add noise.
        val duplicateValue = dao.getAll().any {
            it.value.trim().equals(trimmedValue, ignoreCase = true)
        }
        if (duplicateValue) return@withContext false

        dao.insert(
            GlobalMemoryEntity(
                key = trimmedKey,
                value = trimmedValue,
                category = category.trim(),
                source = GlobalMemoryEntity.SOURCE_AUTO,
                createdAt = now,
                updatedAt = now,
                enabled = true
            )
        )
        true
    }

    override suspend fun getAll(): List<GlobalMemoryEntity> =
        withContext(Dispatchers.IO) { dao.getAll() }

    override suspend fun getEnabled(): List<GlobalMemoryEntity> =
        withContext(Dispatchers.IO) { dao.getEnabled() }

    override suspend fun search(query: String): List<GlobalMemoryEntity> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) dao.getAll() else dao.search(query.trim())
        }

    override suspend fun getById(id: Long): GlobalMemoryEntity? =
        withContext(Dispatchers.IO) { dao.getById(id) }

    override suspend fun getByKey(key: String): GlobalMemoryEntity? =
        withContext(Dispatchers.IO) { dao.getByKey(key.trim()) }

    override suspend fun setEnabled(id: Long, enabled: Boolean): Int =
        withContext(Dispatchers.IO) {
            dao.setEnabled(id, enabled, System.currentTimeMillis())
        }

    suspend fun disable(id: Long) = withContext(Dispatchers.IO) {
        dao.disable(id, System.currentTimeMillis())
    }

    override suspend fun delete(id: Long) = withContext(Dispatchers.IO) {
        dao.delete(id)
    }

    suspend fun deleteByKey(key: String): Int = withContext(Dispatchers.IO) {
        dao.deleteByKey(key.trim())
    }
}
