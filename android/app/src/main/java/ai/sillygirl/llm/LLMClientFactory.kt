package ai.sillygirl.llm

import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.config.ReasoningEffort

/**
 * Single place that maps the configured provider to a concrete client.
 *
 * Used by the acting agent and by background jobs (post-task memory
 * extraction, manual "extract memories" from history) so they all honour the
 * same provider/model/base-url and Kimi temperature rules.
 *
 * [reasoningEffort] is read on every request, not captured once, so changing
 * the current conversation's effort during a run takes effect on the next
 * model call.
 */
object LLMClientFactory {

    fun create(
        provider: String,
        apiKey: String,
        model: String,
        baseUrl: String,
        reasoningEffort: () -> ReasoningEffort = { ReasoningEffort.OFF },
    ): LLMClientInterface {
        val temperature = when (provider) {
            ConfigRepository.PROVIDER_KIMI -> 0.6
            else -> 0.1
        }
        return when (provider) {
            ConfigRepository.PROVIDER_ANTHROPIC -> AnthropicClient(
                apiKey = apiKey,
                model = model,
                baseUrl = baseUrl,
                reasoningEffort = reasoningEffort,
            )
            ConfigRepository.PROVIDER_OLLAMA -> OllamaClient(
                model = model,
                baseUrl = baseUrl,
                reasoningEffort = reasoningEffort,
            )
            else -> LLMClient(
                apiKey = apiKey,
                model = model,
                baseUrl = baseUrl,
                temperature = temperature,
                provider = provider,
                reasoningEffort = reasoningEffort,
            )
        }
    }
}
