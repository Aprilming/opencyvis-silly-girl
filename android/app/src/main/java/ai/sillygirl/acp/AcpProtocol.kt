package ai.sillygirl.acp

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON-RPC 2.0 protocol helpers for the Agent Client Protocol (ACP).
 */
object AcpProtocol {

    const val PROTOCOL_VERSION = 1

    data class PermissionOption(
        val optionId: String,
        val name: String,
        val kind: String,
    )

    data class PermissionPrompt(
        val requestId: Any,
        val title: String,
        val options: List<PermissionOption>,
    )

    fun buildInitializeRequest(id: Int): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", "initialize")
        put("params", JSONObject().apply {
            put("protocolVersion", PROTOCOL_VERSION)
            put("clientCapabilities", JSONObject())
            put("clientInfo", JSONObject().apply {
                put("name", "sillygirl-android")
                put("version", "2.1.3")
            })
        })
    }.toString()

    fun buildSessionNewRequest(id: Int, cwd: String): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", "session/new")
        put("params", JSONObject().apply {
            put("cwd", cwd.trim().ifEmpty { "." })
            put("mcpServers", JSONArray())
        })
    }.toString()

    fun buildSessionPromptRequest(id: Int, sessionId: String, promptText: String): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", "session/prompt")
        put("params", JSONObject().apply {
            put("sessionId", sessionId)
            put("prompt", JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "text")
                    put("text", promptText)
                })
            })
        })
    }.toString()

    fun buildSessionCancelNotification(sessionId: String): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("method", "session/cancel")
        put("params", JSONObject().apply {
            put("sessionId", sessionId)
        })
    }.toString()

    fun buildPermissionResponseSelected(id: Any, optionId: String): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", JSONObject().apply {
            put("outcome", JSONObject().apply {
                put("outcome", "selected")
                put("optionId", optionId)
            })
        })
    }.toString()

    fun buildPermissionResponseCancelled(id: Any): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", JSONObject().apply {
            put("outcome", JSONObject().apply {
                put("outcome", "cancelled")
            })
        })
    }.toString()

    fun buildPermissionResponse(id: Any, params: JSONObject?, autoApprove: Boolean): String {
        val options = parsePermissionOptions(params?.optJSONArray("options"))
        val selectedId = selectPermissionOptionId(options, autoApprove)
        return if (selectedId != null) {
            buildPermissionResponseSelected(id, selectedId)
        } else {
            buildPermissionResponseCancelled(id)
        }
    }

    fun parsePermissionPrompt(id: Any, params: JSONObject?): PermissionPrompt {
        val toolCall = params?.optJSONObject("toolCall")
        val title = toolCall?.optString("title").orEmpty()
            .ifBlank { params?.optString("title").orEmpty() }
            .ifBlank { "Tool permission requested" }
        val options = parsePermissionOptions(params?.optJSONArray("options"))
        return PermissionPrompt(requestId = id, title = title, options = options)
    }

    fun parsePermissionOptions(options: JSONArray?): List<PermissionOption> {
        if (options == null || options.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until options.length()) {
                val obj = options.optJSONObject(i) ?: continue
                val optionId = obj.optString("optionId")
                if (optionId.isBlank()) continue
                val kind = obj.optString("kind")
                val name = obj.optString("name").ifBlank { kind.ifBlank { optionId } }
                add(PermissionOption(optionId = optionId, name = name, kind = kind))
            }
        }
    }

    fun selectPermissionOptionId(options: List<PermissionOption>, autoApprove: Boolean): String? {
        if (options.isEmpty()) return null
        val preferredKinds = if (autoApprove) {
            listOf("allow_once", "allow_always")
        } else {
            listOf("reject_once", "reject_always")
        }
        for (kind in preferredKinds) {
            options.firstOrNull { it.kind.equals(kind, ignoreCase = true) }?.let { return it.optionId }
        }
        return if (autoApprove) options.first().optionId else null
    }

    fun extractMessageChunk(params: JSONObject?): String? {
        val update = params?.optJSONObject("update") ?: return null
        val kind = update.optString("sessionUpdate")
        if (kind != "agent_message_chunk" && kind != "agent_message") return null
        return extractContentText(update)
    }

    fun extractThoughtChunk(params: JSONObject?): String? {
        val update = params?.optJSONObject("update") ?: return null
        if (update.optString("sessionUpdate") != "agent_thought_chunk") return null
        return extractContentText(update)
    }

    fun extractToolCallTitle(params: JSONObject?): String? {
        val update = params?.optJSONObject("update") ?: return null
        val kind = update.optString("sessionUpdate")
        if (kind != "tool_call" && kind != "tool_call_update") return null
        val title = update.optString("title").trim()
        val status = update.optString("status").trim()
        return when {
            title.isNotEmpty() && status.isNotEmpty() -> "$title ($status)"
            title.isNotEmpty() -> title
            status.isNotEmpty() -> "Tool $status"
            else -> if (kind == "tool_call") "Tool call" else null
        }
    }

    fun isNewToolCall(params: JSONObject?): Boolean =
        params?.optJSONObject("update")?.optString("sessionUpdate") == "tool_call"

    fun formatAgentInfo(initResult: JSONObject?): String {
        val info = initResult?.optJSONObject("agentInfo")
        val name = info?.optString("name").orEmpty().ifBlank { "ACP Agent" }
        val version = info?.optString("version").orEmpty()
        return if (version.isNotBlank()) "$name $version" else name
    }

    fun composeTaskPrompt(instructions: String, task: String): String {
        val trimmed = instructions.trim()
        return if (trimmed.isNotEmpty()) "$trimmed\n\nTask:\n$task" else task
    }

    private fun extractContentText(update: JSONObject): String? {
        val contentObj = update.optJSONObject("content")
        if (contentObj != null) {
            if (contentObj.optString("type", "text") == "text") {
                return contentObj.optString("text").takeIf { it.isNotEmpty() }
            }
            return null
        }
        val contentArr = update.optJSONArray("content")
        if (contentArr != null) {
            val sb = StringBuilder()
            for (i in 0 until contentArr.length()) {
                val item = contentArr.optJSONObject(i) ?: continue
                if (item.optString("type", "text") == "text") {
                    sb.append(item.optString("text"))
                }
            }
            return sb.toString().takeIf { it.isNotEmpty() }
        }
        return null
    }
}
