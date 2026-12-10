package ai.sillygirl.llm

import ai.sillygirl.config.ConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Account balance returned by DeepSeek's `/user/balance` endpoint. */
data class DeepSeekBalance(
    val currency: String,
    val total: String,
) {
    /** e.g. "¥12.34" for CNY, "$12.34" for USD, "12.34 EUR" otherwise. */
    fun display(): String {
        val symbol = when (currency.uppercase()) {
            "CNY", "RMB" -> "¥"
            "USD" -> "$"
            else -> ""
        }
        return if (symbol.isNotEmpty()) "$symbol$total" else "$total $currency".trim()
    }
}

/**
 * Reads the DeepSeek account balance from the official API.
 *
 * Only official DeepSeek endpoints support this route; callers should gate on
 * [isOfficialEndpoint] so third-party OpenAI-compatible gateways never get an
 * unexpected request. Results (including failures) are cached briefly so the
 * home and conversation screens can both ask without doubling the traffic.
 */
object DeepSeekBalanceClient {

    private const val OFFICIAL_HOST = "api.deepseek.com"
    private const val CACHE_TTL_MS = 60_000L

    private val httpClient = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private val cacheLock = Any()
    private var cachedKey: String? = null
    private var cachedAt: Long = 0L
    private var cachedBalance: DeepSeekBalance? = null

    /** True when [baseUrl] points at DeepSeek's own API rather than a proxy. */
    fun isOfficialEndpoint(baseUrl: String): Boolean {
        val host = baseUrl.trim().toHttpUrlOrNull()?.host ?: return false
        return host.equals(OFFICIAL_HOST, ignoreCase = true)
    }

    /**
     * Fetches the balance for [apiKey]. Returns null when the key is blank, the
     * endpoint is unreachable, or the response cannot be parsed. Set [force] to
     * bypass the short-lived cache (e.g. after switching profiles).
     */
    suspend fun fetch(
        apiKey: String,
        baseUrl: String = ConfigRepository.DEFAULT_DEEPSEEK_BASE_URL,
        force: Boolean = false,
    ): DeepSeekBalance? {
        if (apiKey.isBlank()) return null

        val cacheKey = "$baseUrl|$apiKey"
        if (!force) {
            synchronized(cacheLock) {
                if (cachedKey == cacheKey &&
                    System.currentTimeMillis() - cachedAt < CACHE_TTL_MS
                ) {
                    return cachedBalance
                }
            }
        }

        val balance = withContext(Dispatchers.IO) { request(apiKey, baseUrl) }
        synchronized(cacheLock) {
            cachedKey = cacheKey
            cachedAt = System.currentTimeMillis()
            cachedBalance = balance
        }
        return balance
    }

    private fun request(apiKey: String, baseUrl: String): DeepSeekBalance? {
        val base = baseUrl.trim().toHttpUrlOrNull() ?: return null
        // The balance route lives at the API origin, not under /v1 or /beta.
        val url = base.newBuilder()
            .encodedPath("/user/balance")
            .query(null)
            .fragment(null)
            .build()

        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                parse(body)
            }
        } catch (_: IOException) {
            null
        } catch (_: Exception) {
            // Malformed JSON and similar provider quirks should never crash the UI.
            null
        }
    }

    /** Parses `{ "balance_infos": [{ "currency": "CNY", ... }] }`. */
    internal fun parse(json: String): DeepSeekBalance? {
        if (json.isBlank()) return null
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return null
        }
        val infos = root.optJSONArray("balance_infos") ?: return null
        val balances = (0 until infos.length()).mapNotNull { index ->
            val info = infos.optJSONObject(index) ?: return@mapNotNull null
            val total = info.optString("total_balance")
            if (total.isBlank()) return@mapNotNull null
            DeepSeekBalance(
                currency = info.optString("currency", ""),
                total = total,
            )
        }
        // Prefer the default settlement currency when several are returned.
        return balances.firstOrNull { it.currency.equals("CNY", ignoreCase = true) }
            ?: balances.firstOrNull()
    }
}
