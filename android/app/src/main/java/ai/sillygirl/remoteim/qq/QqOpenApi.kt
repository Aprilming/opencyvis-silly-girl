package ai.sillygirl.remoteim.qq

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Result of a QQ OpenAPI send call, preserving error codes for smart fallbacks. */
data class QqSendResult(
    val ok: Boolean,
    val httpCode: Int = 0,
    val errorCode: Int = 0,
    val errorMessage: String = ""
) {
    /** QQ Bot rejects plain text containing non-whitelisted URLs. */
    val isUrlBlocked: Boolean
        get() = !ok && (
            errorCode == 40054005 ||
                errorCode == 40034014 ||
                errorMessage.contains("url", ignoreCase = true) ||
                errorMessage.contains("链接")
            )

    /** Passive reply window expired (>5 min) or msg_id quota exhausted/invalid. */
    val isPassiveReplyInvalid: Boolean
        get() = !ok && (
            errorCode == 304023 ||
                errorCode == 40034005 ||
                errorCode == 22009 ||
                errorMessage.contains("msg_id", ignoreCase = true) ||
                errorMessage.contains("expired", ignoreCase = true) ||
                errorMessage.contains("过期") ||
                errorMessage.contains("超限") ||
                errorMessage.contains("被动")
            )

    fun describe(): String = buildString {
        if (httpCode > 0) append("HTTP $httpCode")
        if (errorCode != 0) {
            if (isNotEmpty()) append(' ')
            append("code=$errorCode")
        }
        if (errorMessage.isNotBlank()) {
            if (isNotEmpty()) append(": ")
            append(errorMessage)
        }
        if (isEmpty()) append("unknown QQ API error")
    }

    companion object {
        val OK = QqSendResult(ok = true, httpCode = 200)
    }
}

/** Internal abstraction over [QqOpenApi] for unit testing [QqChannel]. */
internal interface QqApiClient {
    suspend fun sendText(
        chatId: String,
        text: String,
        messageId: String?,
        msgSeq: Int
    ): QqSendResult

    suspend fun uploadImage(chatId: String, imageBytes: ByteArray): String?

    suspend fun sendMedia(
        chatId: String,
        fileInfo: String,
        caption: String?,
        messageId: String?,
        msgSeq: Int
    ): QqSendResult
}

/**
 * Minimal QQ official-bot HTTP client.
 *
 * Auth flow: POST bots.qq.com/app/getAppAccessToken with AppID + ClientSecret,
 * then every API call carries `Authorization: QQBot <access_token>`.
 *
 * Docs: https://bot.q.qq.com/wiki/develop/api-v2/
 */
class QqOpenApi(
    private val appId: String,
    private val clientSecret: String,
    private val apiBase: String = DEFAULT_API_BASE,
    private val fallbackWsUrl: String = DEFAULT_WS_URL
) : QqApiClient {
    companion object {
        private const val TAG = "QqOpenApi"
        const val DEFAULT_API_BASE = "https://api.sgroup.qq.com"
        const val DEFAULT_WS_URL = "wss://api.sgroup.qq.com/websocket"
        const val SANDBOX_API_BASE = "https://sandbox.api.sgroup.qq.com"
        const val SANDBOX_WS_URL = "wss://sandbox.api.sgroup.qq.com/websocket"
        private const val TOKEN_URL = "https://bots.qq.com/app/getAppAccessToken"
        private const val TOKEN_REFRESH_MARGIN_MS = 5 * 60 * 1000L
        private const val MAX_UPLOAD_BYTES = 5 * 1024 * 1024

        private val JSON = "application/json; charset=utf-8".toMediaType()
    }

    private val base = apiBase.trimEnd('/')

    private val client = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val tokenMutex = Mutex()

    @Volatile
    private var accessToken: String? = null

    @Volatile
    private var tokenExpiresAt: Long = 0

    /** Get (and cache) an app access token. Refreshes 5 minutes before expiry. */
    suspend fun getAccessToken(forceRefresh: Boolean = false): String = tokenMutex.withLock {
        val cached = accessToken
        if (!forceRefresh && cached != null &&
            System.currentTimeMillis() < tokenExpiresAt - TOKEN_REFRESH_MARGIN_MS
        ) {
            return@withLock cached
        }

        withContext(Dispatchers.IO) {
            val json = JSONObject().apply {
                put("appId", appId)
                put("clientSecret", clientSecret)
            }
            val req = Request.Builder()
                .url(TOKEN_URL)
                .post(json.toString().toRequestBody(JSON))
                .build()

            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string() ?: throw RuntimeException("Empty token response")
                if (!resp.isSuccessful) {
                    throw RuntimeException("getAppAccessToken failed: HTTP ${resp.code} $raw")
                }
                val obj = JSONObject(raw)
                val token = obj.optString("access_token", "")
                if (token.isBlank()) {
                    throw RuntimeException("getAppAccessToken failed: $raw")
                }
                val ttlSeconds = obj.optString("expires_in", "7200").toLongOrNull() ?: 7200L
                accessToken = token
                tokenExpiresAt = System.currentTimeMillis() + ttlSeconds * 1000L
                Log.i(TAG, "Access token refreshed (ttl=${ttlSeconds}s)")
                token
            }
        }
    }

    private data class HttpJsonResponse(
        val httpCode: Int,
        val isSuccessful: Boolean,
        val json: JSONObject?,
        val rawBody: String
    )

    /** Resolve the WebSocket gateway URL, falling back to the public endpoint. */
    suspend fun getGatewayUrl(): String {
        for (path in listOf("gateway", "gateway/bot")) {
            val resp = authedJson("GET", path)
            if (resp.isSuccessful) {
                val url = resp.json?.optString("url", "").orEmpty()
                if (url.isNotBlank()) return url
            }
        }
        Log.w(TAG, "Could not resolve gateway URL, using $fallbackWsUrl")
        return fallbackWsUrl
    }

    /**
     * Send a text reply (passive when [messageId] is non-null, proactive when null).
     * @param messageId inbound message ID for passive replies, or null for proactive
     * @param msgSeq 1-based sequence number unique per [messageId]
     */
    override suspend fun sendText(
        chatId: String,
        text: String,
        messageId: String?,
        msgSeq: Int
    ): QqSendResult {
        val body = QqProtocol.textMessageBody(text, messageId, msgSeq)
        val resp = authedJson("POST", QqProtocol.targetPath(chatId, "messages"), body)
        return checkSendResponse(resp, "sendText")
    }

    /**
     * Upload an image and return its `file_info` token.
     * Uploading does NOT consume the passive-reply budget.
     */
    override suspend fun uploadImage(chatId: String, imageBytes: ByteArray): String? {
        if (imageBytes.size > MAX_UPLOAD_BYTES) {
            Log.w(TAG, "Image too large to upload: ${imageBytes.size} bytes")
            return null
        }
        val resp = authedJson(
            "POST",
            QqProtocol.targetPath(chatId, "files"),
            QqProtocol.imageUploadBody(imageBytes)
        )
        if (!resp.isSuccessful) {
            Log.e(TAG, "uploadImage failed: HTTP ${resp.httpCode} ${resp.rawBody}")
            return null
        }

        val fileInfo = resp.json?.optString("file_info", "").orEmpty()
        if (fileInfo.isBlank()) {
            Log.e(TAG, "Upload response missing file_info: ${resp.rawBody}")
            return null
        }
        return fileInfo
    }

    /** Send a previously uploaded media [fileInfo] with optional [caption]. */
    override suspend fun sendMedia(
        chatId: String,
        fileInfo: String,
        caption: String?,
        messageId: String?,
        msgSeq: Int
    ): QqSendResult {
        val body = QqProtocol.mediaMessageBody(fileInfo, caption, messageId, msgSeq)
        val resp = authedJson("POST", QqProtocol.targetPath(chatId, "messages"), body)
        return checkSendResponse(resp, "sendMedia")
    }

    /**
     * Upload and send an image (screenshot). Uploading does not consume the
     * passive-reply budget; sending the media message does.
     */
    suspend fun sendImage(
        chatId: String,
        imageBytes: ByteArray,
        caption: String?,
        messageId: String?,
        msgSeq: Int
    ): QqSendResult {
        val fileInfo = uploadImage(chatId, imageBytes)
            ?: return QqSendResult(ok = false, errorMessage = "image upload failed")
        return sendMedia(chatId, fileInfo, caption, messageId, msgSeq)
    }

    private fun checkSendResponse(resp: HttpJsonResponse, operation: String): QqSendResult {
        val code = resp.json?.optInt("code", 0) ?: 0
        val message = resp.json?.optString("message", "").orEmpty()
            .ifBlank { resp.rawBody.take(200) }
        if (!resp.isSuccessful || code != 0) {
            Log.e(TAG, "$operation failed: HTTP ${resp.httpCode} code=$code message=$message")
            return QqSendResult(
                ok = false,
                httpCode = resp.httpCode,
                errorCode = code,
                errorMessage = message
            )
        }
        return QqSendResult(ok = true, httpCode = resp.httpCode)
    }

    /**
     * Perform an authenticated request, retrying once after a 401 refresh.
     * Always returns an [HttpJsonResponse] with any parsed error JSON intact.
     */
    private suspend fun authedJson(
        method: String,
        path: String,
        body: JSONObject? = null
    ): HttpJsonResponse = withContext(Dispatchers.IO) {
        var forceRefresh = false

        for (attempt in 0..1) {
            val token = try {
                getAccessToken(forceRefresh)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to obtain access token", e)
                return@withContext HttpJsonResponse(
                    httpCode = 0,
                    isSuccessful = false,
                    json = null,
                    rawBody = "token error: ${e.message}"
                )
            }

            val builder = Request.Builder()
                .url("$base/$path")
                .header("Authorization", "QQBot $token")

            if (method == "GET") {
                builder.get()
            } else {
                builder.post((body ?: JSONObject()).toString().toRequestBody(JSON))
            }

            try {
                client.newCall(builder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.code == 401 && attempt == 0) {
                        Log.w(TAG, "401 from $path, refreshing token and retrying")
                        forceRefresh = true
                    } else {
                        val parsed = raw.takeIf { it.isNotBlank() }?.let {
                            try {
                                JSONObject(it)
                            } catch (e: Exception) {
                                if (resp.isSuccessful) {
                                    Log.e(TAG, "Invalid JSON from $path: $it", e)
                                }
                                null
                            }
                        }
                        if (!resp.isSuccessful) {
                            Log.e(TAG, "$method $path failed: HTTP ${resp.code} $raw")
                        }
                        return@withContext HttpJsonResponse(
                            httpCode = resp.code,
                            isSuccessful = resp.isSuccessful,
                            json = parsed,
                            rawBody = raw
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "$method $path error", e)
                return@withContext HttpJsonResponse(
                    httpCode = 0,
                    isSuccessful = false,
                    json = null,
                    rawBody = e.message ?: e.javaClass.simpleName
                )
            }
        }
        HttpJsonResponse(httpCode = 401, isSuccessful = false, json = null, rawBody = "Unauthorized")
    }
}
