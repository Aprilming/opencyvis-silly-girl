package ai.sillygirl.remoteim.feishu

import android.util.Log
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.remoteim.ImChannel
import ai.sillygirl.remoteim.ImInboundMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class FeishuChannel(
    private val config: ConfigRepository
) : ImChannel {

    companion object {
        private const val TAG = "FeishuChannel"
    }

    override val channelId = "feishu"
    override val isConnected = MutableStateFlow(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var api: FeishuOpenApi? = null
    private var wsClient: FeishuWsClient? = null
    private var connectionMirrorJob: Job? = null
    private var messageHandler: (suspend (ImInboundMessage) -> Unit)? = null

    override suspend fun start() {
        val appId = config.feishuAppId
        val appSecret = config.feishuAppSecret
        if (appId.isBlank() || appSecret.isBlank()) {
            Log.w(TAG, "Feishu credentials not configured")
            return
        }

        api = FeishuOpenApi(appId, appSecret)

        val ws = FeishuWsClient(
            appId = appId,
            appSecret = appSecret,
            onMessage = { chatId, senderId, text, chatType ->
                messageHandler?.invoke(
                    ImInboundMessage(
                        channel = channelId,
                        chatId = chatId,
                        senderId = senderId,
                        text = text,
                        chatType = chatType
                    )
                )
            }
        )
        wsClient = ws
        connectionMirrorJob?.cancel()
        connectionMirrorJob = scope.launch {
            ws.connected.collect { isConnected.value = it }
        }
        ws.connect()

        catchUpMissedMessages()
    }

    override suspend fun stop() {
        wsClient?.disconnect()
        wsClient = null
        connectionMirrorJob?.cancel()
        connectionMirrorJob = null
        api = null
        isConnected.value = false
    }

    private suspend fun catchUpMissedMessages() {
        val chatId = config.feishuTargetChatId
        val allowedId = config.feishuAllowedOpenId
        val lastProcessed = config.feishuLastProcessedMsgTime
        if (chatId.isBlank() || allowedId.isBlank() || lastProcessed == 0L) return

        try {
            val msg = api?.fetchRecentMessages(chatId, allowedId) ?: return
            if (msg.createTime > lastProcessed) {
                Log.i(TAG, "Catch-up: found missed message (age=${System.currentTimeMillis() - msg.createTime}ms)")
                messageHandler?.invoke(
                    ImInboundMessage(
                        channel = channelId,
                        chatId = msg.chatId,
                        senderId = msg.senderId,
                        text = msg.text,
                        chatType = "p2p"
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Catch-up failed: ${e.message}")
        }
    }

    override suspend fun sendText(
        chatId: String,
        text: String,
        replyTo: String?,
        priority: Boolean
    ) {
        val success = api?.sendText(chatId, text) ?: throw IllegalStateException("Not started")
        if (!success) throw RuntimeException("Feishu sendText failed")
    }

    override suspend fun sendPhoto(
        chatId: String,
        photoBytes: ByteArray,
        caption: String?,
        priority: Boolean
    ) {
        val success = api?.sendPhoto(chatId, photoBytes, caption ?: "")
            ?: throw IllegalStateException("Not started")
        if (!success) throw RuntimeException("Feishu sendPhoto failed")
    }

    override suspend fun sendTyping(chatId: String) {
        api?.sendTypingStatus(chatId)
    }

    override fun setMessageHandler(handler: suspend (ImInboundMessage) -> Unit) {
        messageHandler = handler
    }
}
