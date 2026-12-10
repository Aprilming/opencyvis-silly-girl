package ai.sillygirl.engine

import ai.sillygirl.db.GlobalMemoryEntity
import ai.sillygirl.db.GlobalMemoryStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MemoryToolExecutorTest {

    private class FakeMemoryStore(
        initial: List<GlobalMemoryEntity> = emptyList(),
    ) : GlobalMemoryStore {
        private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1L
        private val items = initial.toMutableList()

        override suspend fun getAll(): List<GlobalMemoryEntity> =
            items.sortedByDescending { it.updatedAt }

        override suspend fun getEnabled(): List<GlobalMemoryEntity> =
            items.filter { it.enabled }.sortedByDescending { it.updatedAt }

        override suspend fun search(query: String): List<GlobalMemoryEntity> {
            val q = query.trim()
            if (q.isEmpty()) return getAll()
            return items.filter {
                it.key.contains(q, ignoreCase = true) ||
                    it.value.contains(q, ignoreCase = true) ||
                    it.category.contains(q, ignoreCase = true)
            }.sortedByDescending { it.updatedAt }
        }

        override suspend fun getById(id: Long): GlobalMemoryEntity? =
            items.firstOrNull { it.id == id }

        override suspend fun getByKey(key: String): GlobalMemoryEntity? =
            items.firstOrNull { it.key == key.trim() }

        override suspend fun upsert(
            key: String,
            value: String,
            category: String,
            source: String,
        ): Long {
            val trimmedKey = key.trim()
            val trimmedValue = value.trim()
            val now = System.currentTimeMillis()
            val idx = items.indexOfFirst { it.key == trimmedKey }
            return if (idx >= 0) {
                val existing = items[idx]
                items[idx] = existing.copy(
                    value = trimmedValue,
                    category = category.trim(),
                    source = source,
                    updatedAt = now,
                    enabled = true,
                )
                existing.id
            } else {
                val id = nextId++
                items.add(
                    GlobalMemoryEntity(
                        id = id,
                        key = trimmedKey,
                        value = trimmedValue,
                        category = category.trim(),
                        source = source,
                        createdAt = now,
                        updatedAt = now,
                        enabled = true,
                    )
                )
                id
            }
        }

        override suspend fun update(memory: GlobalMemoryEntity) {
            val idx = items.indexOfFirst { it.id == memory.id }
            require(idx >= 0) { "Missing memory #${memory.id}" }
            items[idx] = memory.copy(updatedAt = System.currentTimeMillis())
        }

        override suspend fun setEnabled(id: Long, enabled: Boolean): Int {
            val idx = items.indexOfFirst { it.id == id }
            if (idx < 0) return 0
            items[idx] = items[idx].copy(enabled = enabled, updatedAt = System.currentTimeMillis())
            return 1
        }

        override suspend fun delete(id: Long): Int {
            return if (items.removeAll { it.id == id }) 1 else 0
        }
    }

    private fun seedStore(): FakeMemoryStore = FakeMemoryStore(
        listOf(
            GlobalMemoryEntity(1L, "默认城市", "杭州", "profile", GlobalMemoryEntity.SOURCE_USER, 100L, 300L, true),
            GlobalMemoryEntity(2L, "居住城市", "杭州市西湖区", "profile", GlobalMemoryEntity.SOURCE_AUTO, 100L, 200L, true),
            GlobalMemoryEntity(3L, "旧习惯", "不再使用", "preference", GlobalMemoryEntity.SOURCE_AI, 100L, 100L, false),
        )
    )

    @Test
    fun `list returns all entries including disabled with ids`() = runBlocking {
        val executor = MemoryToolExecutor(seedStore())
        val result = executor.execute(mapOf("memory_action" to "list"))

        assertTrue(result.ok)
        assertFalse(result.mutated)
        assertTrue(result.message.contains("total=3, enabled=2, disabled=1"))
        assertTrue(result.message.contains("id=1 | key=默认城市"))
        assertTrue(result.message.contains("id=3 | key=旧习惯 | category=preference | enabled=false"))
    }

    @Test
    fun `list supports category filter and search supports query`() = runBlocking {
        val executor = MemoryToolExecutor(seedStore())

        val filtered = executor.execute(
            mapOf("memory_action" to "list", "memory_category" to "profile")
        )
        assertTrue(filtered.ok)
        assertTrue(filtered.message.contains("total=2"))
        assertFalse(filtered.message.contains("旧习惯"))

        val searched = executor.execute(
            mapOf("memory_action" to "search", "memory_query" to "西湖")
        )
        assertTrue(searched.ok)
        assertTrue(searched.message.contains("id=2 | key=居住城市"))
        assertFalse(searched.message.contains("id=1"))
    }

    @Test
    fun `add creates new memory and upserts existing key`() = runBlocking {
        val store = seedStore()
        val executor = MemoryToolExecutor(store)

        val added = executor.execute(
            mapOf(
                "memory_action" to "add",
                "memory_key" to "咖啡偏好",
                "memory_value" to "少冰美式",
                "memory_category" to "preference",
            )
        )
        assertTrue(added.ok)
        assertTrue(added.mutated)
        assertTrue(added.message.startsWith("Added memory #4"))
        assertEquals("少冰美式", store.getByKey("咖啡偏好")?.value)

        val updated = executor.execute(
            mapOf(
                "memory_action" to "add",
                "memory_key" to "咖啡偏好",
                "memory_value" to "热拿铁",
                "memory_category" to "preference",
            )
        )
        assertTrue(updated.ok)
        assertTrue(updated.mutated)
        assertTrue(updated.message.startsWith("Updated existing memory #4"))
        assertEquals("热拿铁", store.getByKey("咖啡偏好")?.value)
    }

    @Test
    fun `update edits value, category, enabled, and renames key safely`() = runBlocking {
        val store = seedStore()
        val executor = MemoryToolExecutor(store)

        // Update by id and rename via memory_new_key
        val res = executor.execute(
            mapOf(
                "memory_action" to "update",
                "memory_id" to 1,
                "memory_new_key" to "所在城市",
                "memory_value" to "杭州市西湖区",
                "memory_category" to "profile",
            )
        )
        assertTrue(res.ok)
        assertTrue(res.mutated)
        val entry = store.getById(1L)!!
        assertEquals("所在城市", entry.key)
        assertEquals("杭州市西湖区", entry.value)

        // Renaming to an already existing key is rejected cleanly
        val conflict = executor.execute(
            mapOf(
                "memory_action" to "update",
                "memory_id" to 1,
                "memory_new_key" to "居住城市",
            )
        )
        assertFalse(conflict.ok)
        assertFalse(conflict.mutated)
        assertTrue(conflict.message.contains("already exists on memory #2"))
    }

    @Test
    fun `delete removes by id or key and enable_disable toggle status`() = runBlocking {
        val store = seedStore()
        val executor = MemoryToolExecutor(store)

        val enabled = executor.execute(mapOf("memory_action" to "enable", "memory_id" to 3))
        assertTrue(enabled.ok)
        assertTrue(enabled.mutated)
        assertTrue(store.getById(3L)!!.enabled)

        val disabled = executor.execute(mapOf("memory_action" to "disable", "memory_key" to "旧习惯"))
        assertTrue(disabled.ok)
        assertTrue(disabled.mutated)
        assertFalse(store.getById(3L)!!.enabled)

        val deleted = executor.execute(mapOf("memory_action" to "delete", "memory_id" to 2))
        assertTrue(deleted.ok)
        assertTrue(deleted.mutated)
        assertNull(store.getById(2L))

        val missing = executor.execute(mapOf("memory_action" to "delete", "memory_id" to 999))
        assertFalse(missing.ok)
        assertFalse(missing.mutated)
    }

    @Test
    fun `invalid action and missing fields return clear errors`() = runBlocking {
        val executor = MemoryToolExecutor(seedStore())

        val invalid = executor.execute(mapOf("memory_action" to "truncate"))
        assertFalse(invalid.ok)
        assertTrue(invalid.message.contains("Invalid memory_action"))

        val badAdd = executor.execute(mapOf("memory_action" to "add", "memory_key" to "only_key"))
        assertFalse(badAdd.ok)

        val badUpdate = executor.execute(mapOf("memory_action" to "update", "memory_value" to "no_target"))
        assertFalse(badUpdate.ok)
    }
}
