package ai.sillygirl.remoteim.qq

import org.json.JSONObject
import org.junit.Test
import java.util.Base64

class QqProtocolTest {

    @Test
    fun `identify uses QQBot token and group-c2c intent`() {
        val frame = QqProtocol.buildIdentify("abc123")
        val d = frame.getJSONObject("d")

        assert(frame.getInt("op") == QqProtocol.OP_IDENTIFY)
        assert(d.getString("token") == "QQBot abc123")
        assert(d.getInt("intents") == (1 shl 25))
        assert(d.getJSONArray("shard").getInt(0) == 0)
        assert(d.getJSONArray("shard").getInt(1) == 1)
    }

    @Test
    fun `resume carries session and sequence`() {
        val frame = QqProtocol.buildResume("tok", "session-1", 42)
        val d = frame.getJSONObject("d")

        assert(frame.getInt("op") == QqProtocol.OP_RESUME)
        assert(d.getString("token") == "QQBot tok")
        assert(d.getString("session_id") == "session-1")
        assert(d.getLong("seq") == 42L)
    }

    @Test
    fun `heartbeat uses null before the first dispatch`() {
        val frame = QqProtocol.buildHeartbeat(null)
        assert(frame.getInt("op") == QqProtocol.OP_HEARTBEAT)
        assert(frame.get("d") == JSONObject.NULL)

        val later = QqProtocol.buildHeartbeat(7)
        assert(later.getLong("d") == 7L)
    }

    @Test
    fun `text body includes passive reply fields`() {
        val body = QqProtocol.textMessageBody("打开设置", "msg-1", 2)

        assert(body.getInt("msg_type") == 0)
        assert(body.getString("content") == "打开设置")
        assert(body.getString("msg_id") == "msg-1")
        assert(body.getInt("msg_seq") == 2)
    }

    @Test
    fun `text body omits reply fields for proactive sends`() {
        val body = QqProtocol.textMessageBody("hi", null, 0)
        assert(!body.has("msg_id"))
        assert(!body.has("msg_seq"))
    }

    @Test
    fun `text is truncated to QQ limit`() {
        val longText = "a".repeat(QqProtocol.MAX_TEXT_LENGTH + 100)
        val body = QqProtocol.textMessageBody(longText, null, 0)
        assert(body.getString("content").length == QqProtocol.MAX_TEXT_LENGTH)
    }

    @Test
    fun `image upload body base64-encodes the bytes`() {
        val bytes = byteArrayOf(1, 2, 3, 4, 5)
        val body = QqProtocol.imageUploadBody(bytes)

        assert(body.getInt("file_type") == 1)
        assert(body.getString("file_name") == "screenshot.jpg")
        assert(Base64.getDecoder().decode(body.getString("file_data")).contentEquals(bytes))
    }

    @Test
    fun `media body uses msg_type 7 and file_info`() {
        val body = QqProtocol.mediaMessageBody("file-info-1", "", "msg-1", 1)

        assert(body.getInt("msg_type") == 7)
        assert(body.getJSONObject("media").getString("file_info") == "file-info-1")
        assert(body.getString("content").isNotEmpty())
        assert(body.getString("msg_id") == "msg-1")
        assert(body.getInt("msg_seq") == 1)
    }

    @Test
    fun `target path routes users and groups separately`() {
        assert(QqProtocol.targetPath("user-open-id", "messages") == "v2/users/user-open-id/messages")
        assert(QqProtocol.targetPath("group:group-open-id", "files") == "v2/groups/group-open-id/files")
        assert(QqProtocol.targetPath("group:g", "messages") == "v2/groups/g/messages")
    }

    @Test
    fun `parses C2C message`() {
        val data = JSONObject(
            """{"id":"m1","content":"打开设置","author":{"user_openid":"u1"}}"""
        )

        val inbound = QqProtocol.parseInbound(QqProtocol.EVENT_C2C_MESSAGE, data)!!

        assert(inbound.messageId == "m1")
        assert(inbound.chatId == "u1")
        assert(inbound.senderId == "u1")
        assert(inbound.text == "打开设置")
        assert(inbound.chatType == "private")
    }

    @Test
    fun `parses group at-message and prefixes chat id`() {
        val data = JSONObject(
            """{"id":"m2","content":"/status","group_openid":"g1","author":{"member_openid":"u2"}}"""
        )

        val inbound = QqProtocol.parseInbound(QqProtocol.EVENT_GROUP_AT_MESSAGE, data)!!

        assert(inbound.chatId == "group:g1")
        assert(inbound.senderId == "u2")
        assert(inbound.chatType == "group")
    }

    @Test
    fun `ignores unrelated events and malformed payloads`() {
        val data = JSONObject("""{"id":"m1","content":"x","author":{"user_openid":"u1"}}""")
        assert(QqProtocol.parseInbound("AT_MESSAGE_CREATE", data) == null)
        assert(QqProtocol.parseInbound(QqProtocol.EVENT_C2C_MESSAGE, null) == null)
        assert(QqProtocol.parseInbound(QqProtocol.EVENT_C2C_MESSAGE, JSONObject("{}")) == null)
        assert(
            QqProtocol.parseInbound(
                QqProtocol.EVENT_C2C_MESSAGE,
                JSONObject("""{"id":"m1","content":"x","author":{}}""")
            ) == null
        )
    }

    @Test
    fun `trims whitespace around inbound content`() {
        val data = JSONObject(
            """{"id":"m1","content":"  /pair 123456  ","author":{"user_openid":"u1"}}"""
        )
        assert(QqProtocol.parseInbound(QqProtocol.EVENT_C2C_MESSAGE, data)!!.text == "/pair 123456")
    }
}
