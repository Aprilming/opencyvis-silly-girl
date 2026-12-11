package ai.sillygirl.remoteim.dingtalk

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** Parsed inbound message from DingTalk Stream Mode robot callback. */
data class DingTalkInbound(
    val messageId: String,
    val chatId: String,
    val senderId: String,
    val text: String,
    val chatType: String, // "private" or "group"
    val sessionWebhook: String? = null,
    val sessionWebhookExpiredTime: Long = 0L,
    val robotCode: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Pure protocol helpers for DingTalk Stream Mode (v1.0) and enterprise internal
 * robot messaging. Kept Android-free so every parser and payload builder can be
 * exercised directly in JVM unit tests.
 */
object DingTalkProtocol {
    const val TYPE_SYSTEM = "SYSTEM"
    const val TYPE_CALLBACK = "CALLBACK"
    const val TYPE_EVENT = "EVENT"

    const val TOPIC_PING = "ping"
    const val TOPIC_DISCONNECT = "disconnect"
    const val CALLBACK_BOT_MESSAGE = "/v1.0/im/bot/messages/get"

    const val MAX_TEXT_LENGTH = 4000

    /**
     * Build the POST `/v1.0/gateway/connections/open` request payload.
     */
    fun buildOpenConnectionBody(
        clientId: String,
        clientSecret: String,
        ua: String = "sillygirl-android/1.0"
    ): JSONObject = JSONObject().apply {
        put("clientId", clientId)
        put("clientSecret", clientSecret)
        put(
            "subscriptions",
            JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("type", TYPE_CALLBACK)
                        put("topic", CALLBACK_BOT_MESSAGE)
                    }
                )
            }
        )
        put("ua", ua)
    }

    /**
     * Combine DingTalk's `endpoint` and single-use `ticket` into a WebSocket URL.
     *
     * DingTalk returns `endpoint` either as a full `wss://.../connect` URL or as a
     * bare hostname; both forms are normalized safely.
     */
    fun buildWsUrl(endpoint: String, ticket: String): String {
        val trimmed = endpoint.trim()
        val encodedTicket = URLEncoder.encode(ticket.trim(), "UTF-8")
        val baseUrl = when {
            trimmed.startsWith("wss://", ignoreCase = true) ||
                trimmed.startsWith("ws://", ignoreCase = true) -> trimmed
            trimmed.contains("/") -> "wss://$trimmed"
            else -> "wss://$trimmed:443/connect"
        }
        val separator = if (baseUrl.contains("?")) "&" else "?"
        return "$baseUrl${separator}ticket=$encodedTicket"
    }

    /**
     * Build a Stream Mode ACK frame (used for SYSTEM ping/disconnect as well as
     * CALLBACK / EVENT acknowledgements).
     */
    fun buildAckFrame(
        messageId: String,
        data: String = "{}",
        code: Int = 200,
        message: String = "OK"
    ): JSONObject = JSONObject().apply {
        put("code", code)
        put(
            "headers",
            JSONObject().apply {
                put("contentType", "application/json")
                put("messageId", messageId)
            }
        )
        put("message", message)
        put("data", data)
    }

    /**
     * Parse a DingTalk Stream Mode frame into a [DingTalkInbound] message, or
     * return null for non-bot-message frames or unsupported/empty messages.
     */
    fun parseInbound(frame: JSONObject): DingTalkInbound? {
        val type = frame.optString("type", "")
        if (type != TYPE_CALLBACK) return null

        val headers = frame.optJSONObject("headers")
        val topic = headers?.optString("topic", "").orEmpty()
        if (topic.isNotEmpty() && topic != CALLBACK_BOT_MESSAGE) return null

        val rawData = frame.opt("data") ?: return null
        val data = when (rawData) {
            is JSONObject -> rawData
            is String -> if (rawData.isBlank()) {
                return null
            } else {
                try {
                    JSONObject(rawData)
                } catch (_: Exception) {
                    return null
                }
            }
            else -> return null
        }

        val text = extractText(data)
        if (text.isBlank()) return null

        val senderStaffId = data.optString("senderStaffId", "").trim()
        val senderId = senderStaffId.ifBlank { data.optString("senderId", "").trim() }
        if (senderId.isBlank()) return null

        val conversationType = data.optString("conversationType", "1").trim()
        val isPrivate = conversationType == "1"
        val conversationId = data.optString("conversationId", "").trim()

        // For 1:1 chats, chatId is senderStaffId so both passive replies and
        // proactive oToMessages/batchSend (scheduled tasks / notification triage)
        // share the same identifier stored in dingtalkAllowedStaffId.
        val chatId = if (isPrivate) {
            senderId
        } else {
            conversationId.ifBlank { senderId }
        }

        val messageId = data.optString("msgId", "").trim()
            .ifBlank { headers?.optString("messageId", "").orEmpty().trim() }
        if (messageId.isBlank()) return null

        val sessionWebhook = data.optString("sessionWebhook", "").trim().ifBlank { null }
        val webhookExpire = data.optLong("sessionWebhookExpiredTime", 0L)
        val robotCode = data.optString("robotCode", "").trim().ifBlank { null }
        val createAt = data.optLong("createAt", 0L).takeIf { it > 0L }
            ?: System.currentTimeMillis()

        return DingTalkInbound(
            messageId = messageId,
            chatId = chatId,
            senderId = senderId,
            text = text,
            chatType = if (isPrivate) "private" else "group",
            sessionWebhook = sessionWebhook,
            sessionWebhookExpiredTime = webhookExpire,
            robotCode = robotCode,
            timestamp = createAt
        )
    }

    /** Extract plain text from DingTalk `text` or `richText` robot payloads. */
    fun extractText(data: JSONObject): String {
        val msgType = data.optString("msgtype", "text")
        return when (msgType) {
            "text" -> data.optJSONObject("text")?.optString("content", "").orEmpty().trim()
            "richText" -> {
                val list = data.optJSONObject("content")?.optJSONArray("richText")
                if (list == null) {
                    ""
                } else {
                    buildString {
                        for (i in 0 until list.length()) {
                            val item = list.optJSONObject(i) ?: continue
                            val piece = item.optString("text", "")
                            if (piece.isNotBlank()) {
                                if (isNotEmpty()) append(' ')
                                append(piece.trim())
                            }
                        }
                    }.trim()
                }
            }
            else -> ""
        }
    }

    /** Build `/v1.0/robot/oToMessages/batchSend` body for a plain text message. */
    fun oToTextBody(robotCode: String, userId: String, content: String): JSONObject =
        JSONObject().apply {
            put("robotCode", robotCode)
            put("userIds", JSONArray().put(userId))
            put("msgKey", "sampleText")
            put("msgParam", JSONObject().put("content", content).toString())
        }

    /** Build `/v1.0/robot/oToMessages/batchSend` body for an uploaded image. */
    fun oToImageBody(robotCode: String, userId: String, mediaId: String): JSONObject =
        JSONObject().apply {
            put("robotCode", robotCode)
            put("userIds", JSONArray().put(userId))
            put("msgKey", "sampleImageMsg")
            put("msgParam", JSONObject().put("photoURL", mediaId).toString())
        }

    /** Build a `sessionWebhook` text reply payload. */
    fun sessionWebhookTextBody(content: String): JSONObject = JSONObject().apply {
        put("msgtype", "text")
        put("text", JSONObject().put("content", content))
    }

    /** Split long text into chunks no larger than [maxLen], preferring newline boundaries. */
    fun splitText(text: String, maxLen: Int = MAX_TEXT_LENGTH): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= maxLen) return listOf(trimmed)

        val chunks = mutableListOf<String>()
        var remaining = trimmed
        while (remaining.length > maxLen) {
            val window = remaining.substring(0, maxLen)
            val breakAt = window.lastIndexOf('\n').takeIf { it > maxLen / 2 }
                ?: window.lastIndexOf(' ').takeIf { it > maxLen / 2 }
                ?: maxLen
            chunks.add(remaining.substring(0, breakAt).trimEnd())
            remaining = remaining.substring(breakAt).trimStart()
        }
        if (remaining.isNotEmpty()) chunks.add(remaining)
        return chunks
    }
}
