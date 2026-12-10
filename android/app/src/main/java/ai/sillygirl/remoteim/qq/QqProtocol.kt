package ai.sillygirl.remoteim.qq

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** One inbound QQ message, already normalized to the IM channel model. */
data class QqInbound(
    val messageId: String,
    val chatId: String,
    val senderId: String,
    val text: String,
    val chatType: String,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Pure QQ official-bot protocol helpers (payload construction / parsing).
 *
 * Kept free of Android and network dependencies so it can be unit tested on
 * the JVM. See https://bot.q.qq.com/wiki/develop/api-v2/
 */
internal object QqProtocol {

    const val OP_DISPATCH = 0
    const val OP_HEARTBEAT = 1
    const val OP_IDENTIFY = 2
    const val OP_RESUME = 6
    const val OP_RECONNECT = 7
    const val OP_INVALID_SESSION = 9
    const val OP_HELLO = 10
    const val OP_HEARTBEAT_ACK = 11

    /** GROUP_AND_C2C_EVENT — covers C2C_MESSAGE_CREATE and GROUP_AT_MESSAGE_CREATE. */
    const val INTENT_GROUP_AND_C2C = 1 shl 25

    const val EVENT_C2C_MESSAGE = "C2C_MESSAGE_CREATE"
    const val EVENT_GROUP_AT_MESSAGE = "GROUP_AT_MESSAGE_CREATE"
    const val EVENT_READY = "READY"
    const val EVENT_RESUMED = "RESUMED"

    /** QQ recommends keeping text under 2000 Unicode characters. */
    const val MAX_TEXT_LENGTH = 2000

    /**
     * Passive replies allowed per inbound message for a C2C chat.
     * QQ currently documents 4-5; use the conservative value.
     */
    const val MAX_PASSIVE_REPLIES = 4

    /** Group chat IDs are encoded as "group:<group_openid>" inside ImChannel. */
    const val GROUP_PREFIX = "group:"

    fun buildIdentify(
        accessToken: String,
        os: String = "android",
        browser: String = "Silly Girl",
        device: String = "Silly Girl"
    ): JSONObject = JSONObject().apply {
        put("op", OP_IDENTIFY)
        put(
            "d",
            JSONObject().apply {
                put("token", "QQBot $accessToken")
                put("intents", INTENT_GROUP_AND_C2C)
                put("shard", JSONArray().put(0).put(1))
                put(
                    "properties",
                    JSONObject().apply {
                        put("\$os", os)
                        put("\$browser", browser)
                        put("\$device", device)
                    }
                )
            }
        )
    }

    fun buildResume(accessToken: String, sessionId: String, seq: Long): JSONObject =
        JSONObject().apply {
            put("op", OP_RESUME)
            put(
                "d",
                JSONObject().apply {
                    put("token", "QQBot $accessToken")
                    put("session_id", sessionId)
                    put("seq", seq)
                }
            )
        }

    fun buildHeartbeat(seq: Long?): JSONObject = JSONObject().apply {
        put("op", OP_HEARTBEAT)
        put("d", seq ?: JSONObject.NULL)
    }

    fun truncateText(text: String): String =
        if (text.length <= MAX_TEXT_LENGTH) text else text.substring(0, MAX_TEXT_LENGTH)

    /** Body for POST .../messages with msg_type=0 (plain text). */
    fun textMessageBody(text: String, messageId: String?, msgSeq: Int): JSONObject =
        JSONObject().apply {
            put("content", truncateText(text))
            put("msg_type", 0)
            if (!messageId.isNullOrBlank()) {
                put("msg_id", messageId)
                put("msg_seq", msgSeq)
            }
        }

    /** Body for POST .../files with msg_type=1 (image). */
    fun imageUploadBody(imageBytes: ByteArray, fileName: String = "screenshot.jpg"): JSONObject =
        JSONObject().apply {
            put("file_type", 1)
            put("file_name", fileName)
            put("file_data", Base64.getEncoder().encodeToString(imageBytes))
        }

    /** Body for POST .../messages with msg_type=7 (rich media). */
    fun mediaMessageBody(
        fileInfo: String,
        caption: String?,
        messageId: String?,
        msgSeq: Int
    ): JSONObject = JSONObject().apply {
        // QQ expects a non-empty content placeholder for media messages.
        put("content", truncateText(caption?.takeIf { it.isNotBlank() } ?: " "))
        put("msg_type", 7)
        put("media", JSONObject().put("file_info", fileInfo))
        if (!messageId.isNullOrBlank()) {
            put("msg_id", messageId)
            put("msg_seq", msgSeq)
        }
    }

    /**
     * Relative HTTP path for a target chat.
     * @param suffix "messages" or "files"
     */
    fun targetPath(chatId: String, suffix: String): String {
        val openId = chatId.removePrefix(GROUP_PREFIX)
        return if (chatId.startsWith(GROUP_PREFIX)) {
            "v2/groups/$openId/$suffix"
        } else {
            "v2/users/$openId/$suffix"
        }
    }

    /** Parse a dispatch event into [QqInbound], or null if it is not a user message. */
    fun parseInbound(eventType: String, data: JSONObject?): QqInbound? {
        if (data == null) return null
        val messageId = data.optString("id", "")
        if (messageId.isBlank()) return null
        val content = data.optString("content", "").trim()
        val author = data.optJSONObject("author")

        return when (eventType) {
            EVENT_C2C_MESSAGE -> {
                val senderId = author?.optString("user_openid", "").orEmpty()
                    .ifBlank { author?.optString("id", "").orEmpty() }
                if (senderId.isBlank()) return null
                QqInbound(
                    messageId = messageId,
                    chatId = senderId,
                    senderId = senderId,
                    text = content,
                    chatType = "private"
                )
            }

            EVENT_GROUP_AT_MESSAGE -> {
                val groupOpenId = data.optString("group_openid", "")
                val senderId = author?.optString("member_openid", "").orEmpty()
                if (groupOpenId.isBlank() || senderId.isBlank()) return null
                QqInbound(
                    messageId = messageId,
                    chatId = GROUP_PREFIX + groupOpenId,
                    senderId = senderId,
                    text = content,
                    chatType = "group"
                )
            }

            else -> null
        }
    }
}
