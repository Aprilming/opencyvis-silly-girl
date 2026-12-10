package ai.sillygirl.fixtures

import ai.sillygirl.llm.LLMClientInterface

class FakeLlmClient : LLMClientInterface {
    private val responseQueue = ArrayDeque<Map<String, Any?>>()
    private val failureQueue = ArrayDeque<Throwable>()
    val requestHistory = mutableListOf<List<Map<String, Any>>>()

    fun enqueue(vararg responses: Map<String, Any?>) {
        responseQueue.addAll(responses)
    }

    /** Throw these before consuming queued responses, in order. */
    fun failNext(vararg failures: Throwable) {
        failureQueue.addAll(failures)
    }

    override suspend fun chatWithTools(messages: List<Map<String, Any>>): Map<String, Any?> {
        requestHistory.add(messages.toList())
        failureQueue.removeFirstOrNull()?.let { throw it }
        return responseQueue.removeFirstOrNull()
            ?: error("FakeLlmClient: no more responses queued (${requestHistory.size} calls made)")
    }

    override fun shutdown() {}
}
