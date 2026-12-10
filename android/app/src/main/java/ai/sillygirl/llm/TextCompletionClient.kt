package ai.sillygirl.llm

/**
 * Optional capability for clients that can produce a plain text completion
 * without tool calling. Context compression uses this to summarize the oldest
 * part of the conversation; clients that do not implement it fall back to a
 * deterministic summary.
 */
interface TextCompletionClient {
    suspend fun completeText(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 768,
    ): String
}
