package ai.sillygirl.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Lists the models exposed by an OpenAI-compatible, Anthropic, or Ollama endpoint.
 * Used by the settings screen so a Base URL can populate the model field in one tap.
 */
object ModelCatalog {

    private const val CONNECT_TIMEOUT_MS = 15_000L
    private const val READ_TIMEOUT_MS = 20_000L

    private val httpClient = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    suspend fun fetch(provider: String, baseUrl: String, apiKey: String): List<String> =
        withContext(Dispatchers.IO) {
            val base = normalizeBaseUrl(baseUrl)
            if (base.isEmpty()) throw IOException("Base URL is empty")

            val models = when (provider) {
                "ollama" -> fetchOllama(base, apiKey)
                "anthropic" -> fetchAnthropic(base, apiKey)
                else -> fetchOpenAiCompatible(base, apiKey)
            }
            models.map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sortedBy { it.lowercase() }
        }

    /** Tolerate pasted endpoints such as ".../v1/chat/completions". */
    private fun normalizeBaseUrl(raw: String): String =
        raw.trim()
            .trimEnd('/')
            .removeSuffix("/chat/completions")

    private fun fetchOpenAiCompatible(base: String, apiKey: String): List<String> {
        // Most providers put the OpenAI routes under /v1, but custom gateways
        // sometimes expose them at the root. Try both before giving up.
        val urls = if (base.endsWith("/v1")) {
            listOf("$base/models")
        } else {
            listOf("$base/models", "$base/v1/models")
        }
        var lastError: IOException? = null
        for (url in urls) {
            try {
                return parseModels(get(url, apiKey))
            } catch (e: ModelCatalogException) {
                lastError = e
                if (e.code != 404) throw e
            }
        }
        throw lastError ?: IOException("No model endpoint found")
    }

    private fun fetchAnthropic(base: String, apiKey: String): List<String> {
        val url = if (base.endsWith("/v1")) {
            "$base/models?limit=1000"
        } else {
            "$base/v1/models?limit=1000"
        }
        return parseModels(get(url, apiKey, anthropic = true))
    }

    private fun fetchOllama(base: String, apiKey: String): List<String> {
        // Newer Ollama releases also expose the OpenAI-compatible /v1/models route.
        if (base.endsWith("/v1")) return parseModels(get("$base/models", apiKey))
        return try {
            parseModels(get("$base/api/tags", apiKey))
        } catch (e: ModelCatalogException) {
            if (e.code != 404) throw e
            parseModels(get("$base/v1/models", apiKey))
        }
    }

    private fun get(url: String, apiKey: String, anthropic: Boolean = false): String {
        val builder = Request.Builder().url(url).get()
        if (anthropic) {
            // Standard Anthropic auth is x-api-key; this app's client also sends
            // a bearer token, so send both to work behind either kind of proxy.
            if (apiKey.isNotBlank()) {
                builder.addHeader("x-api-key", apiKey)
                builder.addHeader("Authorization", "Bearer $apiKey")
            }
            builder.addHeader("anthropic-version", "2023-06-01")
        } else if (apiKey.isNotBlank()) {
            builder.addHeader("Authorization", "Bearer $apiKey")
        }

        httpClient.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                val detail = if (body.isBlank()) "" else ": ${body.take(200)}"
                throw ModelCatalogException("HTTP ${response.code}$detail", response.code)
            }
            return body
        }
    }

    /** Handles OpenAI/Anthropic `data[].id` and Ollama `models[].name` payloads. */
    private fun parseModels(json: String): List<String> {
        if (json.isBlank()) return emptyList()
        val array = try {
            val root = JSONObject(json)
            root.optJSONArray("data") ?: root.optJSONArray("models")
        } catch (e: Exception) {
            throw IOException("Unexpected model list response", e)
        } ?: return emptyList()

        val ids = mutableListOf<String>()
        for (i in 0 until array.length()) {
            when (val item = array.opt(i)) {
                is JSONObject -> {
                    val id = item.optString("id")
                        .ifEmpty { item.optString("name") }
                        .ifEmpty { item.optString("model") }
                    if (id.isNotEmpty()) ids.add(id)
                }
                is String -> ids.add(item)
            }
        }
        return ids
    }

    private class ModelCatalogException(message: String, val code: Int) : IOException(message)
}
