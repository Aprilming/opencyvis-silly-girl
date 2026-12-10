package ai.sillygirl.config

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One named sub agent the main model can delegate to.
 *
 * [T-sub-agents] A definition carries only the identity and behaviour that is
 * useful to the parent: what to call it, when to pick it, and extra
 * instructions for the child session. The child always runs an isolated,
 * headless LLM loop with sandbox tools only — it never sees or controls the
 * phone screen, so several children can run in parallel safely.
 */
data class SubAgentDefinition(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var description: String,
    var instructions: String = "",
    val isBuiltIn: Boolean = false,
    var sortOrder: Int = 0,
) {
    fun clamped(): SubAgentDefinition = copy(
        name = name.take(SubAgentLimits.NAME_MAX_LENGTH),
        description = description.take(SubAgentLimits.DESCRIPTION_MAX_LENGTH),
        instructions = instructions.take(SubAgentLimits.INSTRUCTIONS_MAX_LENGTH),
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("description", description)
        put("instructions", instructions)
        put("is_built_in", isBuiltIn)
        put("sort_order", sortOrder)
    }

    companion object {
        const val BUILT_IN_ID = "builtin.general"
        const val BUILT_IN_NAME = "General Sub Agent"
        const val BUILT_IN_DESCRIPTION =
            "Open-ended work that needs its own tool loop: research over many rounds, " +
                "digesting bulk output into a conclusion, or running independent branches in parallel."

        fun makeBuiltIn(): SubAgentDefinition = SubAgentDefinition(
            id = BUILT_IN_ID,
            name = BUILT_IN_NAME,
            description = BUILT_IN_DESCRIPTION,
            isBuiltIn = true,
            sortOrder = 0,
        )

        fun fromJson(json: JSONObject): SubAgentDefinition = SubAgentDefinition(
            id = json.optString("id", UUID.randomUUID().toString()),
            name = json.optString("name", ""),
            description = json.optString("description", ""),
            instructions = json.optString("instructions", ""),
            isBuiltIn = json.optBoolean("is_built_in", false),
            sortOrder = json.optInt("sort_order", 0),
        )
    }
}

/**
 * Hard limits shared by the editor, the store's load-time clamp and the
 * roster generator.
 *
 * The roster is injected into the parent's system prompt on every turn, so the
 * count and description length ARE a fixed per-request cost. At the maximum
 * (10 × (40 + 200) chars) the roster is roughly 800 tokens.
 */
object SubAgentLimits {
    const val MAX_COUNT = 10
    const val NAME_MAX_LENGTH = 40
    const val DESCRIPTION_MAX_LENGTH = 200
    const val INSTRUCTIONS_MAX_LENGTH = 4000

    const val DEFAULT_MAX_DEPTH = 1
    const val DEFAULT_MAX_PARALLEL = 3
    const val DEFAULT_MAX_TOOL_CALLS_PER_TURN = 10

    const val MIN_MAX_DEPTH = 0
    const val MAX_MAX_DEPTH = 5
    const val MIN_MAX_PARALLEL = 1
    const val MAX_MAX_PARALLEL = 10
    const val MIN_TOOL_CALLS_PER_TURN = 1
    const val MAX_TOOL_CALLS_PER_TURN = 50
}

/** Limits and roster passed to an agent run. */
data class SubAgentConfig(
    val roster: List<SubAgentDefinition>,
    /** How many sub-agent levels may be nested. 0 disables delegation. */
    val maxDepth: Int = SubAgentLimits.DEFAULT_MAX_DEPTH,
    /** How many sub agents of one parent may run at once. */
    val maxParallel: Int = SubAgentLimits.DEFAULT_MAX_PARALLEL,
    /** How many tool calls one model turn may dispatch. */
    val maxToolCallsPerTurn: Int = SubAgentLimits.DEFAULT_MAX_TOOL_CALLS_PER_TURN,
    /** Steps one sub-agent run may take before it must return a result. */
    val maxStepsPerRun: Int = 24,
) {
    val delegationEnabled: Boolean get() = maxDepth > 0 && roster.isNotEmpty()

    companion object {
        fun disabled(): SubAgentConfig = SubAgentConfig(
            roster = listOf(SubAgentDefinition.makeBuiltIn()),
            maxDepth = 0,
            maxParallel = 1,
            maxToolCallsPerTurn = SubAgentLimits.DEFAULT_MAX_TOOL_CALLS_PER_TURN,
        )
    }
}

/** Roster-level rules, shared by load, save and the tests. */
object SubAgentRoster {

    /**
     * Guarantee the built-in, clamp every field, bound the count and renumber
     * [SubAgentDefinition.sortOrder] densely. Never throws.
     */
    fun normalize(
        input: List<SubAgentDefinition>,
        log: ((String) -> Unit)? = null,
    ): List<SubAgentDefinition> {
        var list = input.toMutableList()

        val builtInIndex = list.indexOfFirst { it.id == SubAgentDefinition.BUILT_IN_ID }
        val builtIn: SubAgentDefinition
        if (builtInIndex >= 0) {
            builtIn = list.removeAt(builtInIndex)
        } else {
            builtIn = SubAgentDefinition.makeBuiltIn()
            log?.invoke("[SubAgents] built-in definition missing — reinserting")
        }

        // Custom entries keep the user's order; ties break by id so the result
        // is deterministic regardless of storage order.
        list.sortWith(compareBy({ it.sortOrder }, { it.id }))

        val allowedCustom = (SubAgentLimits.MAX_COUNT - 1).coerceAtLeast(0)
        if (list.size > allowedCustom) {
            val dropped = list.drop(allowedCustom).map { it.name }
            log?.invoke(
                "[SubAgents] roster over the limit — keeping $allowedCustom of ${list.size}, " +
                    "dropping: ${dropped.joinToString(", ")}"
            )
            list = list.take(allowedCustom).toMutableList()
        }

        val custom = mutableListOf<SubAgentDefinition>()
        for (definition in list) {
            // A custom row must not claim the built-in slot or id.
            if (definition.id == SubAgentDefinition.BUILT_IN_ID) continue
            var clamped = definition.clamped()
            clamped = clamped.copy(isBuiltIn = false, sortOrder = custom.size + 1)
            custom.add(clamped)
        }

        val normalizedBuiltIn = builtIn.clamped().copy(
            isBuiltIn = true,
            sortOrder = 0,
        )
        return listOf(normalizedBuiltIn) + custom
    }

    /**
     * The definition a delegation should run under. Matching is
     * case-insensitive and whitespace-trimmed because the name comes back from
     * a model. A blank name selects the built-in; an unknown name returns null.
     */
    fun resolve(name: String?, roster: List<SubAgentDefinition>): SubAgentDefinition? {
        val raw = name?.trim().orEmpty()
        if (raw.isEmpty()) {
            return roster.firstOrNull { it.id == SubAgentDefinition.BUILT_IN_ID }
                ?: roster.firstOrNull()
        }
        return roster.firstOrNull { it.name.trim().equals(raw, ignoreCase = true) }
    }

    fun nameIsTaken(name: String, roster: List<SubAgentDefinition>, excludingId: String? = null): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        return roster.any {
            it.id != excludingId && it.name.trim().equals(trimmed, ignoreCase = true)
        }
    }
}

/**
 * Persists the roster as a JSON array in the app's shared preferences.
 *
 * Kept separate from [ConfigRepository] so the settings list and the engine
 * read one implementation. Loading never throws and always returns a roster
 * with the built-in entry.
 */
class SubAgentRepository(context: Context) {

    companion object {
        private const val KEY_SUB_AGENTS = "sub_agents"

        internal fun decode(raw: String?): List<SubAgentDefinition> {
            if (raw.isNullOrBlank()) return SubAgentRoster.normalize(emptyList())
            return try {
                val array = JSONArray(raw)
                val decoded = (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let { SubAgentDefinition.fromJson(it) }
                }
                SubAgentRoster.normalize(decoded)
            } catch (_: Exception) {
                SubAgentRoster.normalize(emptyList())
            }
        }

        internal fun encode(roster: List<SubAgentDefinition>): String {
            val array = JSONArray()
            roster.forEach { array.put(it.toJson()) }
            return array.toString()
        }
    }

    private val prefs = context.getSharedPreferences(
        ConfigRepository.PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun load(): List<SubAgentDefinition> = decode(prefs.getString(KEY_SUB_AGENTS, null))

    fun save(roster: List<SubAgentDefinition>) {
        val normalized = SubAgentRoster.normalize(roster)
        prefs.edit().putString(KEY_SUB_AGENTS, encode(normalized)).apply()
    }

    fun upsert(definition: SubAgentDefinition) {
        val current = load().toMutableList()
        val incoming = definition.clamped()
        if (incoming.id == SubAgentDefinition.BUILT_IN_ID) {
            val index = current.indexOfFirst { it.id == SubAgentDefinition.BUILT_IN_ID }
            if (index >= 0) current[index] = incoming else current.add(0, incoming)
        } else {
            val index = current.indexOfFirst { it.id == incoming.id }
            if (index >= 0) {
                current[index] = incoming
            } else {
                if (current.size >= SubAgentLimits.MAX_COUNT) return
                incoming.sortOrder = current.size
                current.add(incoming)
            }
        }
        save(current)
    }

    fun delete(id: String) {
        if (id == SubAgentDefinition.BUILT_IN_ID) return
        save(load().filterNot { it.id == id })
    }

    fun canAdd(): Boolean = load().size < SubAgentLimits.MAX_COUNT
}
