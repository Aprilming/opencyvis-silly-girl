package ai.sillygirl.remoteim.qq

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * QQ official-bot WebSocket long connection.
 *
 * Lifecycle: get gateway URL -> connect -> receive Hello (op 10) -> send
 * Identify (op 2) or Resume (op 6) -> heartbeat (op 1) until closed.
 * All events are text JSON frames.
 */
class QqWsClient(
    private val api: QqOpenApi,
    private val onMessage: suspend (QqInbound) -> Unit
) {
    companion object {
        private const val TAG = "QqWsClient"
        private const val DEDUP_CAPACITY = 128
        private val BACKOFF_MS = longArrayOf(2_000, 5_000, 10_000, 30_000, 60_000)

        /** Close codes that must not be retried. */
        private val FATAL_CLOSE_CODES = setOf(
            4001, 4002, 4010, 4011, 4012, 4013, 4014, 4914, 4915
        )

        /** Close codes that require a fresh Identify (session is no longer valid). */
        private val SESSION_RESET_CODES = setOf(4006, 4007)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var heartbeatJob: Job? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var running = false

    @Volatile
    private var fatal = false

    @Volatile
    private var currentToken: String = ""

    @Volatile
    private var sessionId: String? = null

    @Volatile
    private var lastSeq: Long? = null

    @Volatile
    private var heartbeatIntervalMs: Long = 45_000L

    @Volatile
    private var awaitingHeartbeatAck = false

    @Volatile
    private var backoffIndex = 0

    /** Incremented per connection so late callbacks from old sockets are ignored. */
    @Volatile
    private var connectionGeneration = 0

    private val recentMessageIds: MutableSet<String> = Collections.newSetFromMap(
        object : LinkedHashMap<String, Boolean>(DEDUP_CAPACITY, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
                return size > DEDUP_CAPACITY
            }
        }
    )

    private fun newListener(generation: Int) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (generation != connectionGeneration) return
            Log.i(TAG, "WebSocket connected, waiting for Hello")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (generation != connectionGeneration) return
            scope.launch {
                if (generation == connectionGeneration) handlePayload(text)
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (generation != connectionGeneration) return
            Log.i(TAG, "WebSocket closed: $code $reason")
            handleSocketGone(code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (generation != connectionGeneration) return
            Log.e(TAG, "WebSocket failure: ${t.message}")
            handleSocketGone(response?.code ?: -1)
        }
    }

    fun connect() {
        if (running) return
        running = true
        fatal = false
        backoffIndex = 0
        scope.launch { connectInternal() }
    }

    fun disconnect() {
        running = false
        connectionGeneration++
        stopHeartbeat()
        reconnectJob?.cancel()
        reconnectJob = null
        try {
            webSocket?.close(1000, "disconnect")
        } catch (_: Exception) {
            // ignore
        }
        webSocket = null
        _connected.value = false
    }

    private suspend fun connectInternal() {
        if (!running || fatal) return

        val token = try {
            api.getAccessToken()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get access token, will retry", e)
            scheduleReconnect()
            return
        }
        val url = try {
            api.getGatewayUrl()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get gateway URL, will retry", e)
            scheduleReconnect()
            return
        }

        if (!running || fatal) return

        currentToken = token
        Log.i(TAG, "Connecting to QQ gateway: $url")

        connectionGeneration++
        val generation = connectionGeneration
        webSocket?.cancel()
        webSocket = client.newWebSocket(
            Request.Builder().url(url).build(),
            newListener(generation)
        )
    }

    private suspend fun handlePayload(raw: String) {
        val json = try {
            JSONObject(raw)
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring malformed frame: ${raw.take(200)}", e)
            return
        }

        when (val op = json.optInt("op", -1)) {
            QqProtocol.OP_HELLO -> handleHello(json)
            QqProtocol.OP_HEARTBEAT_ACK -> {
                awaitingHeartbeatAck = false
                Log.v(TAG, "Heartbeat ACK")
            }
            QqProtocol.OP_DISPATCH -> handleDispatch(json)
            QqProtocol.OP_RECONNECT -> {
                Log.i(TAG, "Server requested reconnect")
                _connected.value = false
                stopHeartbeat()
                backoffIndex = 0
                webSocket?.cancel()
                scheduleReconnect()
            }
            QqProtocol.OP_INVALID_SESSION -> {
                Log.w(TAG, "Invalid session, re-identifying")
                _connected.value = false
                stopHeartbeat()
                sessionId = null
                lastSeq = null
                backoffIndex = 0
                webSocket?.cancel()
                scheduleReconnect()
            }
            else -> Log.d(TAG, "Unhandled op=$op")
        }
    }

    private fun handleHello(json: JSONObject) {
        val interval = json.optJSONObject("d")
            ?.optLong("heartbeat_interval", 45_000L)
            ?: 45_000L
        heartbeatIntervalMs = interval.coerceAtLeast(1_000L)
        Log.i(TAG, "Hello received, heartbeat=${heartbeatIntervalMs}ms")

        val sid = sessionId
        val seq = lastSeq
        val frame = if (sid != null && seq != null) {
            Log.i(TAG, "Resuming session $sid at seq=$seq")
            QqProtocol.buildResume(currentToken, sid, seq)
        } else {
            Log.i(TAG, "Sending Identify")
            QqProtocol.buildIdentify(
                accessToken = currentToken,
                device = android.os.Build.MODEL ?: "android"
            )
        }
        webSocket?.send(frame.toString())
        startHeartbeat()
    }

    private suspend fun handleDispatch(json: JSONObject) {
        json.optLong("s", -1L).takeIf { it >= 0 }?.let { lastSeq = it }

        val eventType = json.optString("t", "")
        when (eventType) {
            QqProtocol.EVENT_READY -> {
                sessionId = json.optJSONObject("d")?.optString("session_id")
                onConnected()
            }
            QqProtocol.EVENT_RESUMED -> onConnected()
            else -> {
                val inbound = QqProtocol.parseInbound(eventType, json.optJSONObject("d"))
                if (inbound != null) {
                    val fresh = synchronized(recentMessageIds) {
                        recentMessageIds.add(inbound.messageId)
                    }
                    if (!fresh) {
                        Log.d(TAG, "Duplicate message ignored: ${inbound.messageId}")
                        return
                    }
                    try {
                        onMessage(inbound)
                    } catch (e: Exception) {
                        Log.e(TAG, "Inbound handler failed", e)
                    }
                }
            }
        }
    }

    private fun onConnected() {
        _connected.value = true
        backoffIndex = 0
        Log.i(TAG, "QQ gateway ready")
    }

    private fun startHeartbeat() {
        stopHeartbeat()
        awaitingHeartbeatAck = false
        heartbeatJob = scope.launch {
            while (isActive && running) {
                delay(heartbeatIntervalMs)
                if (!running) break
                if (awaitingHeartbeatAck) {
                    Log.w(TAG, "Heartbeat ACK timeout — zombie QQ connection, reconnecting")
                    _connected.value = false
                    awaitingHeartbeatAck = false
                    webSocket?.cancel()
                    scheduleReconnect()
                    break
                }
                awaitingHeartbeatAck = true
                val sent = webSocket?.send(QqProtocol.buildHeartbeat(lastSeq).toString()) == true
                if (!sent) {
                    Log.w(TAG, "Failed to send heartbeat — reconnecting")
                    _connected.value = false
                    awaitingHeartbeatAck = false
                    webSocket?.cancel()
                    scheduleReconnect()
                    break
                }
            }
        }
    }

    private fun stopHeartbeat() {
        awaitingHeartbeatAck = false
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun handleSocketGone(code: Int) {
        _connected.value = false
        stopHeartbeat()

        if (!running) return

        if (code in FATAL_CLOSE_CODES) {
            Log.e(TAG, "Fatal QQ gateway close code $code, stopping")
            fatal = true
            running = false
            return
        }

        if (code in SESSION_RESET_CODES) {
            Log.w(TAG, "Session invalidated (code $code), will re-identify")
            sessionId = null
            lastSeq = null
        }

        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (!running || fatal) return
        if (reconnectJob?.isActive == true) return

        val delayMs = BACKOFF_MS[backoffIndex.coerceAtMost(BACKOFF_MS.lastIndex)]
        if (backoffIndex < BACKOFF_MS.lastIndex) backoffIndex++

        Log.i(TAG, "Reconnecting in ${delayMs}ms")
        reconnectJob = scope.launch {
            delay(delayMs)
            if (running && !fatal) connectInternal()
        }
    }
}
