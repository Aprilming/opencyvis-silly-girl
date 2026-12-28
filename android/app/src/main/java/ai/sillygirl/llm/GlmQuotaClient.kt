package ai.sillygirl.llm

import ai.sillygirl.config.ConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * One quota bucket from Zhipu/GLM's Coding Plan usage endpoint.
 *
 * [percentage] is the used percentage reported by the API; [remainingPercentage]
 * is the complement clamped to 0..100. [unit] identifies the window:
 * 3 = 5-hour rolling window, 6 = weekly window, 5 = monthly window.
 */
data class GlmQuotaLimit(
    val type: String,
    val unit: Int,
    val number: Int,
    val usage: Long,
    val currentValue: Long,
    val remaining: Long,
    val percentage: Int,
    val nextResetTime: Long,
) {
    val remainingPercentage: Int
        get() = (100 - percentage).coerceIn(0, 100)
}

/** Coding Plan quota summary returned by [GlmQuotaClient]. */
data class GlmQuota(
    val level: String,
    val limits: List<GlmQuotaLimit>,
) {
    val fiveHourLimit: GlmQuotaLimit?
        get() = limits.firstOrNull { it.unit == UNIT_FIVE_HOURS }

    val weeklyLimit: GlmQuotaLimit?
        get() = limits.firstOrNull { it.unit == UNIT_WEEKLY }

    val monthlyLimit: GlmQuotaLimit?
        get() = limits.firstOrNull { it.unit == UNIT_MONTHLY }

    /** Main bucket for the compact top-bar label, preferring the 5h window. */
    val primaryLimit: GlmQuotaLimit?
        get() = fiveHourLimit ?: weeklyLimit ?: monthlyLimit ?: limits.firstOrNull()

    val remainingPercentage: Int?
        get() = primaryLimit?.remainingPercentage

    companion object {
        const val UNIT_FIVE_HOURS = 3
        const val UNIT_MONTHLY = 5
        const val UNIT_WEEKLY = 6
    }
}

/**
 * Reads the GLM Coding Plan quota from Zhipu's monitor endpoint.
 *
 * Only official Zhipu endpoints (open.bigmodel.cn and api.z.ai) expose this
 * route; callers should gate on [isOfficialEndpoint]. Standard pay-as-you-go
 * keys without a Coding Plan simply return null and callers fall back to the
 * local usage entry. Results (including failures) are cached briefly so the
 * home, conversation, and stats screens do not triple the traffic.
 */
object GlmQuotaClient {

    private const val CACHE_TTL_MS = 60_000L
    private const val QUOTA_PATH = "/api/monitor/usage/quota/limit"
    private val OFFICIAL_HOSTS = listOf("open.bigmodel.cn", "api.z.ai")

    private val httpClient = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private val cacheLock = Any()
    private var cachedKey: String? = null
    private var cachedAt: Long = 0L
    private var cachedQuota: GlmQuota? = null

    /** True when [baseUrl] points at Zhipu's own API rather than a proxy. */
    fun isOfficialEndpoint(baseUrl: String): Boolean {
        val host = baseUrl.trim().toHttpUrlOrNull()?.host ?: return false
        return OFFICIAL_HOSTS.any { host.equals(it, ignoreCase = true) }
    }

    /**
     * Fetches the Coding Plan quota for [apiKey]. Returns null when the key is
     * blank, the endpoint is unreachable, the account has no Coding Plan, or
     * the response cannot be parsed. Set [force] to bypass the short-lived
     * cache (e.g. after switching profiles).
     */
    suspend fun fetch(
        apiKey: String,
        baseUrl: String = ConfigRepository.DEFAULT_GLM_BASE_URL,
        force: Boolean = false,
    ): GlmQuota? {
        if (apiKey.isBlank()) return null

        val cacheKey = "$baseUrl|$apiKey"
        if (!force) {
            synchronized(cacheLock) {
                if (cachedKey == cacheKey &&
                    System.currentTimeMillis() - cachedAt < CACHE_TTL_MS
                ) {
                    return cachedQuota
                }
            }
        }

        val quota = withContext(Dispatchers.IO) { request(apiKey, baseUrl) }
        synchronized(cacheLock) {
            cachedKey = cacheKey
            cachedAt = System.currentTimeMillis()
            cachedQuota = quota
        }
        return quota
    }

    private sealed interface Outcome {
        data class Success(val quota: GlmQuota?) : Outcome
        data object Unauthorized : Outcome
        data object Failed : Outcome
    }

    private fun request(apiKey: String, baseUrl: String): GlmQuota? {
        val base = baseUrl.trim().toHttpUrlOrNull() ?: return null
        // The monitor route lives at the API origin, not under /api/paas/v4.
        val url = base.newBuilder()
            .encodedPath(QUOTA_PATH)
            .query(null)
            .fragment(null)
            .build()

        // Zhipu's monitor endpoint accepts the raw key by default; some
        // deployments expect a Bearer token, so retry once on 401/403.
        return when (val first = requestOnce(url, apiKey, bearer = false)) {
            is Outcome.Success -> first.quota
            is Outcome.Unauthorized -> when (val second = requestOnce(url, apiKey, bearer = true)) {
                is Outcome.Success -> second.quota
                else -> null
            }
            is Outcome.Failed -> null
        }
    }

    private fun requestOnce(url: HttpUrl, apiKey: String, bearer: Boolean): Outcome {
        val authorization = if (bearer) "Bearer $apiKey" else apiKey
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", authorization)
            .header("Accept", "application/json")
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                when {
                    response.code == 401 || response.code == 403 -> Outcome.Unauthorized
                    !response.isSuccessful -> Outcome.Failed
                    else -> {
                        val body = response.body?.string() ?: return Outcome.Failed
                        Outcome.Success(parse(body))
                    }
                }
            }
        } catch (_: IOException) {
            Outcome.Failed
        } catch (_: Exception) {
            // Malformed JSON and similar provider quirks should never crash the UI.
            Outcome.Failed
        }
    }

    /** Parses the Coding Plan quota payload; malformed input returns null. */
    internal fun parse(json: String): GlmQuota? {
        if (json.isBlank()) return null
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return null
        }
        if (root.has("code") && root.optInt("code", 200) != 200) return null
        if (root.has("success") && !root.optBoolean("success", true)) return null

        val data = root.optJSONObject("data") ?: return null
        val level = data.optString("level", "")
        val array = data.optJSONArray("limits") ?: return null
        val limits = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val type = item.optString("type", "")
            if (type != "CREDIT_LIMIT" && type != "TOKENS_LIMIT") return@mapNotNull null

            val usage = item.optLong("usage", 0L).coerceAtLeast(0L)
            val currentValue = item.optLong("currentValue", 0L).coerceAtLeast(0L)
            val remaining = if (item.has("remaining")) {
                item.optLong("remaining", 0L).coerceAtLeast(0L)
            } else {
                (usage - currentValue).coerceAtLeast(0L)
            }
            val rawPercentage = item.optDouble("percentage", -1.0)
            val percentage = if (!rawPercentage.isNaN() && rawPercentage >= 0.0) {
                rawPercentage.roundToInt().coerceIn(0, 100)
            } else if (usage > 0L) {
                (currentValue * 100.0 / usage).roundToInt().coerceIn(0, 100)
            } else {
                0
            }
            GlmQuotaLimit(
                type = type,
                unit = item.optInt("unit", 0),
                number = item.optInt("number", 0),
                usage = usage,
                currentValue = currentValue,
                remaining = remaining,
                percentage = percentage,
                nextResetTime = item.optLong("nextResetTime", 0L),
            )
        }
        if (limits.isEmpty()) return null
        return GlmQuota(level = level, limits = limits)
    }
}
