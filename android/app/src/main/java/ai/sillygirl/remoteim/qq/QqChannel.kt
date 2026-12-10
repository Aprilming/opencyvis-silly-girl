package ai.sillygirl.remoteim.qq

import android.util.Log
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.remoteim.ImChannel
import ai.sillygirl.remoteim.ImInboundMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * QQ official-bot IM channel.
 *
 * Auth: App ID + Client Secret from https://q.qq.com/ (QQ 开放平台).
 * Inbound messages arrive over a WebSocket long connection, so no public
 * webhook URL is required.
 *
 * QQ only allows a small number of passive replies per inbound message
 * (see [QqProtocol.MAX_PASSIVE_REPLIES]). Progress messages are capped one
 * below the limit so that a final completion/error notification still has a
 * slot reserved.
 */
class QqChannel(
    private val config: ConfigRepository
) : ImChannel {

    companion object {
        private const val TAG = "QqChannel"
    }

    override val channelId = "qq"
    override val isConnected = MutableStateFlow(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val replyContexts = ConcurrentHashMap<String, ReplyContext>()

    private var api: QqOpenApi? = null
    private var wsClient: QqWsClient? = null
    private var connectionMirrorJob: Job? = null
    private var messageHandler: (suspend (ImInboundMessage) -> Unit)? = null

    override suspend fun start() {
        val appId = config.qqAppId.trim()
        val appSecret = config.qqAppSecret.trim()
        if (appId.isBlank() || appSecret.isBlank()) {
            Log.w(TAG, "QQ credentials not configured")
            return
        }

        val sandbox = config.qqSandbox
        val client = QqOpenApi(
            appId = appId,
            clientSecret = appSecret,
            apiBase = if (sandbox) QqOpenApi.SANDBOX_API_BASE else QqOpenApi.DEFAULT_API_BASE,
            fallbackWsUrl = if (sandbox) QqOpenApi.SANDBOX_WS_URL else QqOpenApi.DEFAULT_WS_URL
        )
        api = client

        val ws = QqWsClient(client) { inbound ->
            // A new inbound message opens a fresh passive-reply window.
            replyContexts[inbound.chatId] = ReplyContext(inbound.messageId)
            messageHandler?.invoke(
                ImInboundMessage(
                    channel = channelId,
                    chatId = inbound.chatId,
                    senderId = inbound.senderId,
                    text = inbound.text,
                    chatType = inbound.chatType,
                    rawMessageId = inbound.messageId,
                    timestamp = inbound.timestamp
                )
            )
        }
        wsClient = ws

        connectionMirrorJob = scope.launch {
            ws.connected.collect { isConnected.value = it }
        }
        ws.connect()
    }

    override suspend fun stop() {
        wsClient?.disconnect()
        wsClient = null
        connectionMirrorJob?.cancel()
        connectionMirrorJob = null
        api = null
        isConnected.value = false
        replyContexts.clear()
    }

    override suspend fun sendText(
        chatId: String,
        text: String,
        replyTo: String?,
        priority: Boolean
    ) {
        val client = api ?: throw IllegalStateException("QqChannel not started")
        val ctx = replyContexts[chatId]

        val messageId: String?
        val seq: Int
        if (ctx != null) {
            messageId = ctx.messageId
            seq = ctx.nextSequence(priority)
        } else if (!replyTo.isNullOrBlank()) {
            messageId = replyTo
            seq = 1
        } else {
            messageId = null
            seq = 0
        }

        if (seq <= 0) {
            Log.w(TAG, "Dropping outbound text for $chatId (passive reply budget exhausted)")
            return
        }

        if (!client.sendText(chatId, text, messageId, seq)) {
            Log.w(TAG, "sendText failed for $chatId (seq=$seq)")
        }
    }

    override suspend fun sendPhoto(
        chatId: String,
        photoBytes: ByteArray,
        caption: String?,
        priority: Boolean
    ) {
        val client = api ?: throw IllegalStateException("QqChannel not started")
        val ctx = replyContexts[chatId]

        // QQ does not allow proactive messages, so a photo can only be sent
        // inside the passive-reply window opened by an inbound message.
        if (ctx == null) {
            Log.w(TAG, "Dropping outbound photo for $chatId (no active message)")
            return
        }

        val messageId = ctx.messageId
        val seq = ctx.nextSequence(priority)

        if (seq <= 0) {
            Log.w(TAG, "Dropping outbound photo for $chatId (passive reply budget exhausted)")
            return
        }

        if (!client.sendImage(chatId, photoBytes, caption, messageId, seq)) {
            Log.w(TAG, "sendImage failed for $chatId (seq=$seq)")
        }
    }

    override suspend fun sendTyping(chatId: String) {
        // QQ typing state (msg_type=6) would consume a passive reply slot.
        // The agent already sends progress notifications, so keep the budget.
    }

    override fun setMessageHandler(handler: suspend (ImInboundMessage) -> Unit) {
        messageHandler = handler
    }

    /**
     * Tracks the passive-reply budget for one inbound message.
     *
     * Normal (progress) messages may use at most [QqProtocol.MAX_PASSIVE_REPLIES] - 1
     * slots; priority notifications (ask-user / complete / error) may use the last.
     */
    private class ReplyContext(val messageId: String) {
        private var used = 0

        @Synchronized
        fun nextSequence(priority: Boolean): Int {
            val limit = if (priority) {
                QqProtocol.MAX_PASSIVE_REPLIES
            } else {
                QqProtocol.MAX_PASSIVE_REPLIES - 1
            }
            if (used >= limit) return -1
            used++
            return used
        }
    }
}
