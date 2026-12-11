package ai.sillygirl.acp

import android.content.Context
import ai.sillygirl.config.SubAgentDefinition
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID

/**
 * Configuration for one remote Agent Client Protocol (ACP) server
 * (for example, official `agy acp` bridged over WebSocket on a VPS).
 */
data class AcpServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String = "",
    val url: String,
    val token: String = "",
    val cwd: String = "",
    val instructions: String = "",
    val autoApprove: Boolean = true,
    val allowMainAgent: Boolean = true,
    val allowSelfSignedCert: Boolean = false,
    val enabled: Boolean = true,
) {
    fun clamped(): AcpServerConfig = copy(
        name = name.trim().take(40),
        description = description.trim().take(200),
        url = url.trim().take(512),
        token = token.trim().take(512),
        cwd = cwd.trim().take(512),
        instructions = instructions.trim().take(4000),
    )

    fun displayHost(): String =
        runCatching { URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: url.ifBlank { "—" }

    fun toDelegationDefinition(sortOrder: Int): SubAgentDefinition = SubAgentDefinition(
        id = "$DELEGATION_ID_PREFIX$id",
        name = name,
        description = description.ifBlank { "Remote ACP agent ($name)" },
        instructions = instructions,
        isBuiltIn = false,
        sortOrder = sortOrder,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("description", description)
        put("url", url)
        put("token", token)
        put("cwd", cwd)
        put("instructions", instructions)
        put("auto_approve", autoApprove)
        put("allow_main_agent", allowMainAgent)
        put("allow_self_signed_cert", allowSelfSignedCert)
        put("enabled", enabled)
    }

    companion object {
        const val DELEGATION_ID_PREFIX = "acp:"

        fun isAcpDelegationId(id: String): Boolean = id.startsWith(DELEGATION_ID_PREFIX)

        fun serverIdFromDelegationId(id: String): String = id.removePrefix(DELEGATION_ID_PREFIX)

        fun fromJson(json: JSONObject): AcpServerConfig = AcpServerConfig(
            id = json.optString("id", UUID.randomUUID().toString()),
            name = json.optString("name", ""),
            description = json.optString("description", ""),
            url = json.optString("url", ""),
            token = json.optString("token", ""),
            cwd = json.optString("cwd", ""),
            instructions = json.optString("instructions", ""),
            autoApprove = json.optBoolean("auto_approve", true),
            allowMainAgent = json.optBoolean("allow_main_agent", true),
            allowSelfSignedCert = json.optBoolean("allow_self_signed_cert", false),
            enabled = json.optBoolean("enabled", true),
        )
    }
}

/**
 * SharedPreferences-backed store for remote ACP server configurations.
 */
class AcpServerRepository(context: Context) {

    companion object {
        private const val PREFS_NAME = "sillygirl_acp_servers"
        private const val KEY_SERVERS = "servers_json"
        private const val KEY_ACTIVE_ID = "active_server_id"
        private const val KEY_SHOW_THOUGHTS = "show_thoughts"
        const val MAX_SERVERS = 10
    }

    private val prefs = (context.applicationContext ?: context)
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): List<AcpServerConfig> {
        val raw = prefs?.getString(KEY_SERVERS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val cfg = AcpServerConfig.fromJson(obj).clamped()
                    if (cfg.name.isNotBlank() && cfg.url.isNotBlank()) add(cfg)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun findById(id: String): AcpServerConfig? = load().firstOrNull { it.id == id }

    fun loadForMainAgent(): List<AcpServerConfig> =
        load().filter { it.enabled && it.allowMainAgent }

    fun activeServerId(): String? = prefs?.getString(KEY_ACTIVE_ID, null)

    fun setActiveServerId(id: String?) {
        prefs?.edit()?.putString(KEY_ACTIVE_ID, id)?.apply()
    }

    fun showThoughts(): Boolean = prefs?.getBoolean(KEY_SHOW_THOUGHTS, true) ?: true

    fun setShowThoughts(show: Boolean) {
        prefs?.edit()?.putBoolean(KEY_SHOW_THOUGHTS, show)?.apply()
    }

    fun getActiveOrFirst(): AcpServerConfig? {
        val all = load()
        val activeId = activeServerId()
        return all.firstOrNull { it.id == activeId } ?: all.firstOrNull()
    }

    fun canAdd(): Boolean = load().size < MAX_SERVERS

    fun nameIsTaken(name: String, excludeId: String? = null): Boolean {
        val normalized = name.trim().lowercase()
        return load().any { it.id != excludeId && it.name.trim().lowercase() == normalized }
    }

    fun upsert(server: AcpServerConfig): List<AcpServerConfig> {
        val clamped = server.clamped()
        val current = load().toMutableList()
        val idx = current.indexOfFirst { it.id == clamped.id }
        if (idx >= 0) {
            current[idx] = clamped
        } else {
            current.add(clamped)
        }
        save(current)
        if (activeServerId().isNullOrBlank()) {
            setActiveServerId(clamped.id)
        }
        return current
    }

    fun delete(id: String): List<AcpServerConfig> {
        val updated = load().filterNot { it.id == id }
        save(updated)
        if (activeServerId() == id) {
            setActiveServerId(updated.firstOrNull()?.id)
        }
        return updated
    }

    private fun save(servers: List<AcpServerConfig>) {
        val arr = JSONArray()
        for (s in servers) arr.put(s.toJson())
        prefs?.edit()?.putString(KEY_SERVERS, arr.toString())?.apply()
    }
}
