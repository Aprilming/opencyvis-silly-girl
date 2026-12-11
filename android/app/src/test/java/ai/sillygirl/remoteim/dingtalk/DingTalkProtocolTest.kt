package ai.sillygirl.remoteim.dingtalk

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DingTalkProtocolTest {

    @Test
    fun `buildOpenConnectionBody subscribes to robot callback`() {
        val body = DingTalkProtocol.buildOpenConnectionBody("ding_key", "ding_secret")
        assertEquals("ding_key", body.getString("clientId"))
        assertEquals("ding_secret", body.getString("clientSecret"))
        val subs = body.getJSONArray("subscriptions")
        assertEquals(1, subs.length())
        assertEquals("CALLBACK", subs.getJSONObject(0).getString("type"))
        assertEquals("/v1.0/im/bot/messages/get", subs.getJSONObject(0).getString("topic"))
    }

    @Test
    fun `buildWsUrl normalizes full wss endpoint and bare hostname`() {
        assertEquals(
            "wss://wss-open-connection.dingtalk.com:443/connect?ticket=abc-123",
            DingTalkProtocol.buildWsUrl("wss://wss-open-connection.dingtalk.com:443/connect", "abc-123")
        )
        assertEquals(
            "wss://wss-open-connection.dingtalk.com:443/connect?ticket=abc-123",
            DingTalkProtocol.buildWsUrl("wss-open-connection.dingtalk.com", "abc-123")
        )
        assertEquals(
            "wss://wss-open-connection.dingtalk.com/connect?foo=1&ticket=abc+123",
            DingTalkProtocol.buildWsUrl("wss://wss-open-connection.dingtalk.com/connect?foo=1", "abc 123")
        )
    }

    @Test
    fun `buildAckFrame echoes messageId and data`() {
        val ack = DingTalkProtocol.buildAckFrame("msg-42", data = """{"opaque":"xyz"}""")
        assertEquals(200, ack.getInt("code"))
        assertEquals("OK", ack.getString("message"))
        assertEquals("msg-42", ack.getJSONObject("headers").getString("messageId"))
        assertEquals("application/json", ack.getJSONObject("headers").getString("contentType"))
        assertEquals("""{"opaque":"xyz"}""", ack.getString("data"))
    }

    @Test
    fun `parseInbound parses private text callback with JSON string data`() {
        val innerData = JSONObject().apply {
            put("conversationId", "cidPrivate123")
            put("conversationType", "1")
            put("msgId", "msg_001")
            put("msgtype", "text")
            put("text", JSONObject().put("content", "  打开设置  "))
            put("senderStaffId", "staff_888")
            put("senderId", "union_888")
            put("sessionWebhook", "https://oapi.dingtalk.com/robot/sendBySession?session=abc")
            put("sessionWebhookExpiredTime", 1700000000000L)
            put("robotCode", "ding_robot_1")
            put("createAt", 1699999900000L)
        }
        val frame = JSONObject().apply {
            put("specVersion", "1.0")
            put("type", "CALLBACK")
            put(
                "headers",
                JSONObject().apply {
                    put("messageId", "hdr_001")
                    put("topic", "/v1.0/im/bot/messages/get")
                }
            )
            put("data", innerData.toString())
        }

        val parsed = DingTalkProtocol.parseInbound(frame)
        assertNotNull(parsed)
        assertEquals("msg_001", parsed!!.messageId)
        assertEquals("staff_888", parsed.senderId)
        assertEquals("staff_888", parsed.chatId)
        assertEquals("private", parsed.chatType)
        assertEquals("打开设置", parsed.text)
        assertEquals("https://oapi.dingtalk.com/robot/sendBySession?session=abc", parsed.sessionWebhook)
        assertEquals(1700000000000L, parsed.sessionWebhookExpiredTime)
        assertEquals("ding_robot_1", parsed.robotCode)
        assertEquals(1699999900000L, parsed.timestamp)
    }

    @Test
    fun `parseInbound parses group message and uses conversationId as chatId`() {
        val innerData = JSONObject().apply {
            put("conversationId", "cidGroup999")
            put("conversationType", "2")
            put("msgId", "msg_002")
            put("msgtype", "text")
            put("text", JSONObject().put("content", "/status"))
            put("senderStaffId", "staff_123")
        }
        val frame = JSONObject().apply {
            put("type", "CALLBACK")
            put(
                "headers",
                JSONObject().apply {
                    put("messageId", "hdr_002")
                    put("topic", "/v1.0/im/bot/messages/get")
                }
            )
            put("data", innerData.toString())
        }

        val parsed = DingTalkProtocol.parseInbound(frame)
        assertNotNull(parsed)
        assertEquals("group", parsed!!.chatType)
        assertEquals("cidGroup999", parsed.chatId)
        assertEquals("staff_123", parsed.senderId)
        assertEquals("/status", parsed.text)
    }

    @Test
    fun `parseInbound extracts richText content`() {
        val innerData = JSONObject().apply {
            put("conversationType", "1")
            put("msgId", "msg_003")
            put("msgtype", "richText")
            put(
                "content",
                JSONObject().put(
                    "richText",
                    JSONArray()
                        .put(JSONObject().put("text", "你好"))
                        .put(JSONObject().put("pictureDownloadCode", "pic1"))
                        .put(JSONObject().put("text", "帮我查天气"))
                )
            )
            put("senderStaffId", "staff_1")
        }
        val frame = JSONObject().apply {
            put("type", "CALLBACK")
            put("headers", JSONObject().put("topic", "/v1.0/im/bot/messages/get"))
            put("data", innerData.toString())
        }

        val parsed = DingTalkProtocol.parseInbound(frame)
        assertNotNull(parsed)
        assertEquals("你好 帮我查天气", parsed!!.text)
    }

    @Test
    fun `parseInbound ignores SYSTEM ping and empty text`() {
        val ping = JSONObject().apply {
            put("type", "SYSTEM")
            put("headers", JSONObject().put("topic", "ping").put("messageId", "p1"))
            put("data", """{"opaque":"abc"}""")
        }
        assertNull(DingTalkProtocol.parseInbound(ping))

        val emptyText = JSONObject().apply {
            put("type", "CALLBACK")
            put("headers", JSONObject().put("topic", "/v1.0/im/bot/messages/get"))
            put(
                "data",
                JSONObject().apply {
                    put("conversationType", "1")
                    put("msgId", "m1")
                    put("msgtype", "text")
                    put("text", JSONObject().put("content", "   "))
                    put("senderStaffId", "staff_1")
                }.toString()
            )
        }
        assertNull(DingTalkProtocol.parseInbound(emptyText))
    }

    @Test
    fun `oToTextBody and oToImageBody format msgParam as JSON string`() {
        val textBody = DingTalkProtocol.oToTextBody("robot1", "staff1", "hello")
        assertEquals("robot1", textBody.getString("robotCode"))
        assertEquals("staff1", textBody.getJSONArray("userIds").getString(0))
        assertEquals("sampleText", textBody.getString("msgKey"))
        assertEquals("hello", JSONObject(textBody.getString("msgParam")).getString("content"))

        val imgBody = DingTalkProtocol.oToImageBody("robot1", "staff1", "@lADO123")
        assertEquals("sampleImageMsg", imgBody.getString("msgKey"))
        assertEquals("@lADO123", JSONObject(imgBody.getString("msgParam")).getString("photoURL"))
    }

    @Test
    fun `splitText breaks long content cleanly`() {
        val longText = "line1\n" + "a".repeat(80) + "\n" + "b".repeat(80)
        val chunks = DingTalkProtocol.splitText(longText, maxLen = 100)
        assertEquals(2, chunks.size)
        assertTrue(chunks.all { it.length <= 100 })
    }
}
