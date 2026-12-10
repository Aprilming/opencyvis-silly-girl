package ai.sillygirl.engine

import ai.sillygirl.db.GlobalMemoryEntity
import ai.sillygirl.db.GlobalMemoryStore

/**
 * Result of executing one `action_type=memory` tool call.
 *
 * @property ok Whether the requested memory operation succeeded.
 * @property message Human- and model-readable status or listing returned as tool feedback.
 * @property mutated True when the underlying memory store changed and `<global_memory>`
 *   in the active system prompt should be refreshed.
 */
data class MemoryToolResult(
    val ok: Boolean,
    val message: String,
    val mutated: Boolean = false,
)

/**
 * Executes structured CRUD operations on the app's long-term memory database
 * (`global_memories`) on behalf of the main agent and sub-agents.
 *
 * Supported `memory_action` values:
 * - `list`: list all memories (including disabled), optionally filtered by `memory_category` or `memory_query`
 * - `search`: search memories by `memory_query` (and optional `memory_category`)
 * - `add`: add or upsert a memory (`memory_key`, `memory_value`, optional `memory_category`)
 * - `update`: edit an existing memory by `memory_id` or `memory_key` (supports renaming via `memory_new_key` or `memory_key` with `memory_id`, updating `memory_value`, `memory_category`, `memory_enabled`)
 * - `delete`: permanently delete a memory by `memory_id` or `memory_key`
 * - `enable` / `disable`: toggle a memory's enabled state by `memory_id` or `memory_key`
 */
class MemoryToolExecutor(
    private val store: GlobalMemoryStore,
) {
    suspend fun execute(action: Map<String, Any?>): MemoryToolResult {
        val rawOp = (action["memory_action"] as? String)?.trim()?.lowercase().orEmpty()
        val op = when (rawOp) {
            "list", "get_all", "all", "" -> "list"
            "search", "find", "query", "get" -> "search"
            "add", "create", "save", "set", "upsert", "remember" -> "add"
            "update", "edit", "modify", "rename", "merge" -> "update"
            "delete", "remove", "rm", "del" -> "delete"
            "enable" -> "enable"
            "disable" -> "disable"
            else -> return MemoryToolResult(
                ok = false,
                message = "Invalid memory_action '$rawOp'. Use 'list', 'search', 'add', 'update', 'delete', 'enable', or 'disable'.",
            )
        }

        return try {
            when (op) {
                "list" -> handleList(action)
                "search" -> handleSearch(action)
                "add" -> handleAdd(action)
                "update" -> handleUpdate(action)
                "delete" -> handleDelete(action)
                "enable" -> handleSetEnabled(action, enabled = true)
                "disable" -> handleSetEnabled(action, enabled = false)
                else -> MemoryToolResult(false, "Unsupported memory_action '$op'.")
            }
        } catch (e: Exception) {
            MemoryToolResult(false, "Memory operation '$op' failed: ${e.message ?: e::class.java.simpleName}")
        }
    }

    private suspend fun handleList(action: Map<String, Any?>): MemoryToolResult {
        val query = (action["memory_query"] as? String)?.trim().orEmpty()
        val category = (action["memory_category"] as? String)?.trim().orEmpty()
        val items = filterByCategory(
            if (query.isNotEmpty()) store.search(query) else store.getAll(),
            category,
        )
        return MemoryToolResult(
            ok = true,
            message = formatMemoryList(items, filtered = query.isNotEmpty() || category.isNotEmpty()),
            mutated = false,
        )
    }

    private suspend fun handleSearch(action: Map<String, Any?>): MemoryToolResult {
        val query = ((action["memory_query"] as? String)
            ?: (action["keyword"] as? String)
            ?: (action["memory_key"] as? String))?.trim().orEmpty()
        val category = (action["memory_category"] as? String)?.trim().orEmpty()
        val items = filterByCategory(
            if (query.isNotEmpty()) store.search(query) else store.getAll(),
            category,
        )
        return MemoryToolResult(
            ok = true,
            message = formatMemoryList(items, filtered = query.isNotEmpty() || category.isNotEmpty()),
            mutated = false,
        )
    }

    private suspend fun handleAdd(action: Map<String, Any?>): MemoryToolResult {
        val key = (action["memory_key"] as? String)?.trim().orEmpty()
        val value = (action["memory_value"] as? String)?.trim().orEmpty()
        val category = (action["memory_category"] as? String)?.trim().orEmpty()
        if (key.isEmpty() || value.isEmpty()) {
            return MemoryToolResult(
                ok = false,
                message = "memory add requires non-empty memory_key and memory_value.",
            )
        }
        val existed = store.getByKey(key) != null
        val id = store.upsert(
            key = key,
            value = value,
            category = category,
            source = GlobalMemoryEntity.SOURCE_AI,
        )
        val verb = if (existed) "Updated existing" else "Added"
        val catLabel = category.ifBlank { "(none)" }
        return MemoryToolResult(
            ok = true,
            message = "$verb memory #$id (key=$key, category=$catLabel): $value",
            mutated = true,
        )
    }

    private suspend fun handleUpdate(action: Map<String, Any?>): MemoryToolResult {
        val targetId = extractLong(action["memory_id"])
        val rawKey = (action["memory_key"] as? String)?.trim().orEmpty()
        val rawNewKey = (action["memory_new_key"] as? String)?.trim().orEmpty()

        val existing = resolveTarget(targetId, rawKey)
            ?: return MemoryToolResult(
                ok = false,
                message = targetNotFoundMessage("update", targetId, rawKey),
            )

        val newKey = when {
            rawNewKey.isNotEmpty() -> rawNewKey
            targetId != null && rawKey.isNotEmpty() && rawKey != existing.key -> rawKey
            else -> existing.key
        }

        if (newKey != existing.key) {
            val conflict = store.getByKey(newKey)
            if (conflict != null && conflict.id != existing.id) {
                return MemoryToolResult(
                    ok = false,
                    message = "Cannot rename memory #${existing.id} to key '$newKey': key already exists on memory #${conflict.id}. Update or delete #${conflict.id} first.",
                )
            }
        }

        val hasValue = action.containsKey("memory_value") && action["memory_value"] != null
        val requestedValue = (action["memory_value"] as? String)?.trim()
        if (hasValue && requestedValue.isNullOrEmpty()) {
            return MemoryToolResult(
                ok = false,
                message = "memory_value cannot be blank when updating memory #${existing.id}.",
            )
        }
        val newValue = if (!requestedValue.isNullOrEmpty()) requestedValue else existing.value

        val hasCategory = action.containsKey("memory_category") && action["memory_category"] != null
        val newCategory = if (hasCategory) {
            (action["memory_category"] as? String)?.trim().orEmpty()
        } else {
            existing.category
        }

        val requestedEnabled = extractBoolean(action["memory_enabled"])
        val newEnabled = requestedEnabled ?: existing.enabled

        if (newKey == existing.key &&
            newValue == existing.value &&
            newCategory == existing.category &&
            newEnabled == existing.enabled
        ) {
            return MemoryToolResult(
                ok = true,
                message = "Memory #${existing.id} (key=${existing.key}) unchanged.",
                mutated = false,
            )
        }

        store.update(
            existing.copy(
                key = newKey,
                value = newValue,
                category = newCategory,
                enabled = newEnabled,
                source = GlobalMemoryEntity.SOURCE_AI,
            )
        )
        val catLabel = newCategory.ifBlank { "(none)" }
        return MemoryToolResult(
            ok = true,
            message = "Updated memory #${existing.id} (key=$newKey, category=$catLabel, enabled=$newEnabled): $newValue",
            mutated = true,
        )
    }

    private suspend fun handleDelete(action: Map<String, Any?>): MemoryToolResult {
        val targetId = extractLong(action["memory_id"])
        val rawKey = (action["memory_key"] as? String)?.trim().orEmpty()
        val existing = resolveTarget(targetId, rawKey)
            ?: return MemoryToolResult(
                ok = false,
                message = targetNotFoundMessage("delete", targetId, rawKey),
            )
        val deleted = store.delete(existing.id)
        return if (deleted > 0) {
            MemoryToolResult(
                ok = true,
                message = "Deleted memory #${existing.id} (key=${existing.key}).",
                mutated = true,
            )
        } else {
            MemoryToolResult(
                ok = false,
                message = "Failed to delete memory #${existing.id} (key=${existing.key}).",
            )
        }
    }

    private suspend fun handleSetEnabled(
        action: Map<String, Any?>,
        enabled: Boolean,
    ): MemoryToolResult {
        val opName = if (enabled) "enable" else "disable"
        val targetId = extractLong(action["memory_id"])
        val rawKey = (action["memory_key"] as? String)?.trim().orEmpty()
        val existing = resolveTarget(targetId, rawKey)
            ?: return MemoryToolResult(
                ok = false,
                message = targetNotFoundMessage(opName, targetId, rawKey),
            )
        store.setEnabled(existing.id, enabled)
        val verb = if (enabled) "Enabled" else "Disabled"
        return MemoryToolResult(
            ok = true,
            message = "$verb memory #${existing.id} (key=${existing.key}).",
            mutated = true,
        )
    }

    private suspend fun resolveTarget(id: Long?, key: String): GlobalMemoryEntity? {
        if (id != null) {
            store.getById(id)?.let { return it }
        }
        if (key.isNotEmpty()) {
            store.getByKey(key)?.let { return it }
        }
        return null
    }

    private fun targetNotFoundMessage(op: String, id: Long?, key: String): String {
        if (id == null && key.isEmpty()) {
            return "memory $op requires memory_id or memory_key to identify the entry."
        }
        val selector = buildList {
            if (id != null) add("id=$id")
            if (key.isNotEmpty()) add("key='$key'")
        }.joinToString(", ")
        return "Memory not found ($selector). Call memory(memory_action='list') to inspect current entries and IDs."
    }

    private fun filterByCategory(
        items: List<GlobalMemoryEntity>,
        category: String,
    ): List<GlobalMemoryEntity> {
        if (category.isEmpty()) return items
        return items.filter { it.category.trim().equals(category, ignoreCase = true) }
    }

    private fun formatMemoryList(
        items: List<GlobalMemoryEntity>,
        filtered: Boolean,
    ): String {
        if (items.isEmpty()) {
            return if (filtered) "No global memories matched the filter." else "No global memories stored."
        }
        val enabledCount = items.count { it.enabled }
        val disabledCount = items.size - enabledCount
        return buildString {
            append("Global memories (total=")
            append(items.size)
            append(", enabled=")
            append(enabledCount)
            append(", disabled=")
            append(disabledCount)
            append("):\n")
            items.forEach { mem ->
                val cat = mem.category.ifBlank { "(none)" }
                append("- id=")
                append(mem.id)
                append(" | key=")
                append(mem.key)
                append(" | category=")
                append(cat)
                append(" | enabled=")
                append(mem.enabled)
                append(" | source=")
                append(mem.source)
                append(" | value=")
                append(mem.value)
                append('\n')
            }
        }.trimEnd()
    }

    companion object {
        private fun extractLong(value: Any?): Long? = when (value) {
            is Number -> value.toLong()
            is String -> value.trim().toLongOrNull()
            else -> null
        }

        private fun extractBoolean(value: Any?): Boolean? = when (value) {
            is Boolean -> value
            is String -> when (value.trim().lowercase()) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> null
            }
            else -> null
        }
    }
}
