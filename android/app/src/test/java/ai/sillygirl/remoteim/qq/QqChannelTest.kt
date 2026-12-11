package ai.sillygirl.remoteim.qq

import ai.sillygirl.config.ConfigRepository
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QqChannelTest {

    private data class TextCall(
        val chatId: String,
        val text: String,
        val messageId: String?,
        val msgSeq: Int
    )

    private data class MediaCall(
        val chatId: String,
        val fileInfo: String,
        val caption: String?,
        val messageId: String?,
        val msgSeq: Int
    )

    private class FakeQqApi : QqApiClient {
        val textCalls = mutableListOf<TextCall>()
        val mediaCalls = mutableListOf<MediaCall>()
        var uploadResult: String? = "file-info-1"
        var onSendText: (TextCall) -> QqSendResult = { QqSendResult.OK }
        var onSendMedia: (MediaCall) -> QqSendResult = { QqSendResult.OK }

        override suspend fun sendText(
            chatId: String,
            text: String,
            messageId: String?,
            msgSeq: Int
        ): QqSendResult {
            val call = TextCall(chatId, text, messageId, msgSeq)
            textCalls.add(call)
            return onSendText(call)
        }

        override suspend fun uploadImage(chatId: String, imageBytes: ByteArray): String? =
            uploadResult

        override suspend fun sendMedia(
            chatId: String,
            fileInfo: String,
            caption: String?,
            messageId: String?,
            msgSeq: Int
        ): QqSendResult {
            val call = MediaCall(chatId, fileInfo, caption, messageId, msgSeq)
            mediaCalls.add(call)
            return onSendMedia(call)
        }
    }

    private fun newChannel(
        api: FakeQqApi,
        clock: () -> Long = { 1_000_000L }
    ): QqChannel {
        val config = mockk<ConfigRepository>(relaxed = true)
        return QqChannel(config, clock).apply {
            attachApiForTest(api)
        }
    }

    @Test
    fun `reserves priority passive slots after non-priority budget is used`() = runTest {
        val api = FakeQqApi()
        val channel = newChannel(api)
        channel.recordInboundForTest("u1", "msg-1")

        // 3 non-priority messages succeed (MAX_PASSIVE_REPLIES=5, 2 reserved)
        channel.sendText("u1", "p1", priority = false)
        channel.sendText("u1", "p2", priority = false)
        channel.sendText("u1", "p3", priority = false)
        // 4th non-priority is dropped
        channel.sendText("u1", "p4-dropped", priority = false)

        // 2 priority messages still succeed using the reserved passive slots
        channel.sendText("u1", "ask-user", priority = true)
        channel.sendText("u1", "done", priority = true)

        assertEquals(5, api.textCalls.size)
        assertEquals(listOf("p1", "p2", "p3", "ask-user", "done"), api.textCalls.map { it.text })
        assertTrue(api.textCalls.all { it.messageId == "msg-1" })
        assertEquals(listOf(1, 2, 3, 4, 5), api.textCalls.map { it.msgSeq })
    }

    @Test
    fun `proactive fallback sends priority text when no inbound context exists`() = runTest {
        val api = FakeQqApi()
        val channel = newChannel(api)

        channel.sendText("u1", "progress-dropped", priority = false)
        channel.sendText("u1", "scheduled reminder", priority = true)

        assertEquals(1, api.textCalls.size)
        assertEquals("scheduled reminder", api.textCalls[0].text)
        assertNull(api.textCalls[0].messageId)
        assertEquals(0, api.textCalls[0].msgSeq)
    }

    @Test
    fun `expired passive window falls back to proactive for priority and drops progress`() = runTest {
        var now = 1_000_000L
        val api = FakeQqApi()
        val channel = newChannel(api) { now }
        channel.recordInboundForTest("u1", "msg-old")

        // Advance past the 5-minute passive reply TTL
        now += QqProtocol.PASSIVE_REPLY_TTL_MS + 1_000L

        channel.sendText("u1", "progress-dropped", priority = false)
        channel.sendText("u1", "task finished", priority = true)

        assertEquals(1, api.textCalls.size)
        assertEquals("task finished", api.textCalls[0].text)
        assertNull(api.textCalls[0].messageId)
        assertEquals(0, api.textCalls[0].msgSeq)
    }

    @Test
    fun `retries with sanitized URLs when QQ blocks a URL`() = runTest {
        val api = FakeQqApi()
        api.onSendText = { call ->
            if (call.text.contains("https://")) {
                QqSendResult(ok = false, httpCode = 400, errorCode = 40054005, errorMessage = "不允许包含url")
            } else {
                QqSendResult.OK
            }
        }
        val channel = newChannel(api)
        channel.recordInboundForTest("u1", "msg-1")

        channel.sendText("u1", "打开 https://github.com/open", priority = true)

        assertEquals(2, api.textCalls.size)
        assertEquals(1, api.textCalls[0].msgSeq)
        assertEquals(2, api.textCalls[1].msgSeq)
        assertTrue(api.textCalls[1].text.contains("https[:]//github·com/open"))
    }

    @Test
    fun `falls back to proactive when QQ rejects expired msg_id`() = runTest {
        val api = FakeQqApi()
        api.onSendText = { call ->
            if (call.messageId != null) {
                QqSendResult(ok = false, httpCode = 400, errorCode = 304023, errorMessage = "msg_id expired")
            } else {
                QqSendResult.OK
            }
        }
        val channel = newChannel(api)
        channel.recordInboundForTest("u1", "msg-expired")

        channel.sendText("u1", "important result", priority = true)

        assertEquals(2, api.textCalls.size)
        assertEquals("msg-expired", api.textCalls[0].messageId)
        assertNull(api.textCalls[1].messageId)
        assertEquals(0, api.textCalls[1].msgSeq)
    }

    @Test
    fun `image upload failure falls back to sending caption text without wasting slot`() = runTest {
        val api = FakeQqApi().apply { uploadResult = null }
        val channel = newChannel(api)
        channel.recordInboundForTest("u1", "msg-1")

        channel.sendPhoto("u1", byteArrayOf(1, 2, 3), caption = "任务已完成", priority = true)

        assertEquals(0, api.mediaCalls.size)
        assertEquals(1, api.textCalls.size)
        assertEquals("任务已完成", api.textCalls[0].text)
        assertEquals("msg-1", api.textCalls[0].messageId)
        assertEquals(1, api.textCalls[0].msgSeq)
    }

    @Test
    fun `media send failure falls back to caption text`() = runTest {
        val api = FakeQqApi()
        api.onSendMedia = {
            QqSendResult(ok = false, httpCode = 500, errorCode = 50001, errorMessage = "media error")
        }
        val channel = newChannel(api)
        channel.recordInboundForTest("u1", "msg-1")

        channel.sendPhoto("u1", byteArrayOf(1, 2, 3), caption = "任务完成说明", priority = true)

        assertEquals(1, api.mediaCalls.size)
        assertEquals(1, api.textCalls.size)
        assertEquals("任务完成说明", api.textCalls[0].text)
    }

    @Test
    fun `priority send failure throws IOException instead of silently succeeding`() = runTest {
        val api = FakeQqApi()
        api.onSendText = {
            QqSendResult(ok = false, httpCode = 403, errorCode = 11253, errorMessage = "proactive limit reached")
        }
        val channel = newChannel(api)

        try {
            channel.sendText("u1", "alert", priority = true)
            fail("Expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("11253"))
        }
    }

    @Test
    fun `long passive text splits across spare slots`() = runTest {
        val api = FakeQqApi()
        val channel = newChannel(api)
        channel.recordInboundForTest("u1", "msg-1")

        val part1 = "a".repeat(1500)
        val part2 = "b".repeat(1500)
        channel.sendText("u1", "$part1\n$part2", priority = true)

        assertEquals(2, api.textCalls.size)
        assertEquals(part1, api.textCalls[0].text)
        assertEquals(part2, api.textCalls[1].text)
        assertEquals(listOf(1, 2), api.textCalls.map { it.msgSeq })
    }
}
