package ai.sillygirl.remoteim.dingtalk

import ai.sillygirl.config.ConfigRepository
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DingTalkChannelTest {

    private data class OtoTextCall(val userId: String, val text: String, val robotCode: String?)
    private data class WebhookCall(val webhookUrl: String, val text: String)
    private data class OtoImageCall(val userId: String, val mediaId: String, val robotCode: String?)

    private class FakeDingTalkApi : DingTalkApiClient {
        val otoTextCalls = mutableListOf<OtoTextCall>()
        val webhookCalls = mutableListOf<WebhookCall>()
        val otoImageCalls = mutableListOf<OtoImageCall>()

        var uploadResult: String? = "@lADO_media_1"
        var onSendOtoText: (OtoTextCall) -> DingTalkSendResult = { DingTalkSendResult.OK }
        var onSendWebhook: (WebhookCall) -> DingTalkSendResult = { DingTalkSendResult.OK }
        var onSendOtoImage: (OtoImageCall) -> DingTalkSendResult = { DingTalkSendResult.OK }

        override suspend fun sendOtoText(
            userId: String,
            text: String,
            robotCodeOverride: String?
        ): DingTalkSendResult {
            val call = OtoTextCall(userId, text, robotCodeOverride)
            otoTextCalls.add(call)
            return onSendOtoText(call)
        }

        override suspend fun sendSessionWebhookText(
            webhookUrl: String,
            text: String
        ): DingTalkSendResult {
            val call = WebhookCall(webhookUrl, text)
            webhookCalls.add(call)
            return onSendWebhook(call)
        }

        override suspend fun uploadImage(imageBytes: ByteArray): String? = uploadResult

        override suspend fun sendOtoImage(
            userId: String,
            mediaId: String,
            robotCodeOverride: String?
        ): DingTalkSendResult {
            val call = OtoImageCall(userId, mediaId, robotCodeOverride)
            otoImageCalls.add(call)
            return onSendOtoImage(call)
        }
    }

    private fun newChannel(
        api: FakeDingTalkApi,
        clock: () -> Long = { 1_000_000L }
    ): DingTalkChannel {
        val config = mockk<ConfigRepository>(relaxed = true)
        return DingTalkChannel(config, clock).apply {
            attachApiForTest(api)
        }
    }

    @Test
    fun `private text uses oToMessages batchSend with recorded robotCode`() = runTest {
        val api = FakeDingTalkApi()
        val channel = newChannel(api)
        channel.recordSessionForTest(
            chatId = "staff_1",
            sessionWebhook = "https://oapi.dingtalk.com/robot/sendBySession?session=s1",
            robotCode = "ding_bot_1",
            isGroup = false
        )

        channel.sendText("staff_1", "任务完成", priority = true)

        assertEquals(1, api.otoTextCalls.size)
        assertEquals("staff_1", api.otoTextCalls[0].userId)
        assertEquals("任务完成", api.otoTextCalls[0].text)
        assertEquals("ding_bot_1", api.otoTextCalls[0].robotCode)
        assertTrue(api.webhookCalls.isEmpty())
    }

    @Test
    fun `private text falls back to sessionWebhook when oToMessages fails`() = runTest {
        val api = FakeDingTalkApi().apply {
            onSendOtoText = { DingTalkSendResult(ok = false, httpCode = 403, errorMessage = "no permission") }
        }
        val channel = newChannel(api)
        channel.recordSessionForTest(
            chatId = "staff_1",
            sessionWebhook = "https://oapi.dingtalk.com/robot/sendBySession?session=s1",
            webhookExpiredAt = 2_000_000L,
            isGroup = false
        )

        channel.sendText("staff_1", "fallback reply", priority = true)

        assertEquals(1, api.otoTextCalls.size)
        assertEquals(1, api.webhookCalls.size)
        assertEquals("fallback reply", api.webhookCalls[0].text)
    }

    @Test
    fun `group chat uses sessionWebhook directly`() = runTest {
        val api = FakeDingTalkApi()
        val channel = newChannel(api)
        channel.recordSessionForTest(
            chatId = "cid_group_1",
            sessionWebhook = "https://oapi.dingtalk.com/robot/sendBySession?session=grp",
            webhookExpiredAt = 2_000_000L,
            isGroup = true
        )

        channel.sendText("cid_group_1", "暂不支持群聊消息")

        assertTrue(api.otoTextCalls.isEmpty())
        assertEquals(1, api.webhookCalls.size)
        assertEquals("暂不支持群聊消息", api.webhookCalls[0].text)
    }

    @Test
    fun `expired sessionWebhook is not used for fallback and priority throws`() = runTest {
        val api = FakeDingTalkApi().apply {
            onSendOtoText = { DingTalkSendResult(ok = false, httpCode = 500, errorMessage = "server error") }
        }
        val channel = newChannel(api, clock = { 2_000_000L })
        channel.recordSessionForTest(
            chatId = "staff_1",
            sessionWebhook = "https://oapi.dingtalk.com/robot/sendBySession?session=expired",
            webhookExpiredAt = 1_999_000L,
            isGroup = false
        )

        try {
            channel.sendText("staff_1", "important", priority = true)
            fail("Expected IOException for failed priority send")
        } catch (_: IOException) {
            // expected
        }
        assertTrue(api.webhookCalls.isEmpty())
    }

    @Test
    fun `sendPhoto uploads image sends sampleImageMsg and follows with caption`() = runTest {
        val api = FakeDingTalkApi()
        val channel = newChannel(api)

        channel.sendPhoto("staff_1", byteArrayOf(1, 2, 3), caption = "当前屏幕", priority = true)

        assertEquals(1, api.otoImageCalls.size)
        assertEquals("@lADO_media_1", api.otoImageCalls[0].mediaId)
        assertEquals(1, api.otoTextCalls.size)
        assertEquals("当前屏幕", api.otoTextCalls[0].text)
    }

    @Test
    fun `sendPhoto falls back to caption text when upload fails`() = runTest {
        val api = FakeDingTalkApi().apply { uploadResult = null }
        val channel = newChannel(api)

        channel.sendPhoto("staff_1", byteArrayOf(1, 2, 3), caption = "已完成", priority = true)

        assertTrue(api.otoImageCalls.isEmpty())
        assertEquals(1, api.otoTextCalls.size)
        assertEquals("已完成", api.otoTextCalls[0].text)
    }
}
