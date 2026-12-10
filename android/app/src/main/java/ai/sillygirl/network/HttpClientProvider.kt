package ai.sillygirl.network

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttpClient factory so all subsystems (LLM clients, remote IM,
 * MCP, model/skill downloads) reuse a single ConnectionPool and Dispatcher
 * thread pool instead of spawning 15+ independent pools and thread executors.
 */
object HttpClientProvider {

    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(30_000L, TimeUnit.MILLISECONDS)
            .readTimeout(60_000L, TimeUnit.MILLISECONDS)
            .build()
    }

    fun newBuilder(): OkHttpClient.Builder = shared.newBuilder()
}
