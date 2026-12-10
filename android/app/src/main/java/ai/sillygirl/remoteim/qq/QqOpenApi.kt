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
) {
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

    /** Resolve the WebSocket gateway URL, falling back to the public endpoint. */
    suspend fun getGatewayUrl(): String {
        for (path in listOf("gateway", "gateway/bot")) {
            val obj = authedJson("GET", path) ?: continue
            val url = obj.optString("url", "")
            if (url.isNotBlank()) return url
        }
        Log.w(TAG, "Could not resolve gateway URL, using $fallbackWsUrl")
        return fallbackWsUrl
    }

    /**
     * Send a passive text reply.
     * @param messageId inbound message ID; required for QQ passive replies
     * @param msgSeq 1-based sequence number unique per [messageId]
     */
    suspend fun sendText(
        chatId: String,
        text: String,
        messageId: String?,
        msgSeq: Int
    ): Boolean {
        val body = QqProtocol.textMessageBody(text, messageId, msgSeq)
        val resp = authedJson("POST", QqProtocol.targetPath(chatId, "messages"), body)
        return checkSendResponse(resp, "sendText")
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
    ): Boolean {
        val fileInfo = uploadImage(chatId, imageBytes) ?: return false
        val body = QqProtocol.mediaMessageBody(fileInfo, caption, messageId, msgSeq)
        val resp = authedJson("POST", QqProtocol.targetPath(chatId, "messages"), body)
        return checkSendResponse(resp, "sendImage")
    }

    private suspend fun uploadImage(chatId: String, imageBytes: ByteArray): String? {
        if (imageBytes.size > MAX_UPLOAD_BYTES) {
            Log.w(TAG, "Image too large to upload: ${imageBytes.size} bytes")
            return null
        }
        val resp = authedJson(
            "POST",
            QqProtocol.targetPath(chatId, "files"),
            QqProtocol.imageUploadBody(imageBytes)
        ) ?: return null

        val fileInfo = resp.optString("file_info", "")
        if (fileInfo.isBlank()) {
            Log.e(TAG, "Upload response missing file_info: $resp")
            return null
        }
        return fileInfo
    }

    private fun checkSendResponse(resp: JSONObject?, operation: String): Boolean {
        if (resp == null) return false
        val code = resp.optInt("code", 0)
        if (code != 0) {
            Log.e(TAG, "$operation failed: code=$code message=${resp.optString("message")}")
            return false
        }
        return true
    }

    /**
     * Perform an authenticated request, retrying once after a 401 refresh.
     * Returns the parsed JSON body, or null on any failure.
     */
    private suspend fun authedJson(
        method: String,
        path: String,
        body: JSONObject? = null
    ): JSONObject? = withContext(Dispatchers.IO) {
        var forceRefresh = false

        for (attempt in 0..1) {
            val token = try {
                getAccessToken(forceRefresh)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to obtain access token", e)
                return@withContext null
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
                    val raw = resp.body?.string()
                    if (resp.code == 401 && attempt == 0) {
                        Log.w(TAG, "401 from $path, refreshing token and retrying")
                        forceRefresh = true
                    } else if (!resp.isSuccessful) {
                        Log.e(TAG, "$method $path failed: HTTP ${resp.code} $raw")
                        return@withContext null
                    } else {
                        return@withContext raw?.takeIf { it.isNotBlank() }?.let {
                            try {
                                JSONObject(it)
                            } catch (e: Exception) {
                                Log.e(TAG, "Invalid JSON from $path: $it", e)
                                null
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "$method $path error", e)
                return@withContext null
            }
        }
        null
    }
}
