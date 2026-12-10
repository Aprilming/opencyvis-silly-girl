package ai.sillygirl.llm

interface LLMClientInterface {
    suspend fun chatWithTools(messages: List<Map<String, Any>>): Map<String, Any?>

    /**
     * Send one request and return every tool call the model emitted.
     *
     * [T-sub-agents] Models can return several tool calls in one assistant
     * message (OpenAI `parallel_tool_calls`, Anthropic multiple `tool_use`
     * blocks, Ollama's `tool_calls` array). The agent loop needs all of them so
     * independent shell commands and sub-agent delegations can run in parallel
     * under the configured per-turn limit.
     *
     * The default keeps third-party/fake implementations source-compatible: a
     * client that only knows the single-call API is treated as returning one.
     */
    suspend fun chatWithToolsBatch(
        messages: List<Map<String, Any>>,
        mode: ToolSchema.Mode = ToolSchema.Mode.MAIN,
    ): List<Map<String, Any?>> = listOf(chatWithTools(messages))

    /**
     * Register a listener for per-request token/timing accounting.
     *
     * The default is a no-op so test doubles and third-party clients stay
     * source-compatible. Implemented by the real HTTP clients.
     */
    fun setCallObserver(observer: ((LlmCallUsage) -> Unit)?) {}

    fun shutdown()
}
