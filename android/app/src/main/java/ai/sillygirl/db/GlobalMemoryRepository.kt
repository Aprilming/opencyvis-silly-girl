package ai.sillygirl.db

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class GlobalMemoryRepository(context: Context) {
    private val dao = AppDatabase.getInstance(context).globalMemoryDao()

    suspend fun upsert(
        key: String,
        value: String,
        category: String = "",
        source: String = GlobalMemoryEntity.SOURCE_USER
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

    suspend fun update(memory: GlobalMemoryEntity) = withContext(Dispatchers.IO) {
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

    suspend fun getAll(): List<GlobalMemoryEntity> =
        withContext(Dispatchers.IO) { dao.getAll() }

    suspend fun getEnabled(): List<GlobalMemoryEntity> =
        withContext(Dispatchers.IO) { dao.getEnabled() }

    suspend fun search(query: String): List<GlobalMemoryEntity> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) dao.getAll() else dao.search(query.trim())
        }

    suspend fun disable(id: Long) = withContext(Dispatchers.IO) {
        dao.disable(id, System.currentTimeMillis())
    }

    suspend fun delete(id: Long) = withContext(Dispatchers.IO) {
        dao.delete(id)
    }
}
