package ai.sillygirl.config

import android.content.Context
import ai.sillygirl.R
import java.util.Locale

/**
 * Handles the `/ai` command shared by the local composer and Remote IM:
 * no argument lists every saved profile (marking the active one), and an
 * argument switches the default profile by name, model, or unique prefix /
 * substring match.
 */
class AiModelCommandHandler(
    private val profileRepo: ProfileRepository,
    private val strings: Strings = Strings(),
) {

    data class Strings(
        val listTitle: String = "Available AI models:",
        val listHint: String = "Use /ai <name or model> to switch.",
        val switched: String = "Switched to %1\$s (%2\$s · %3\$s)",
        val ambiguous: String = "Multiple profiles match '%1\$s': %2\$s. Please specify the profile name.",
        val notFound: String = "No AI model matched '%1\$s'.",
        val switchFailed: String = "Failed to switch to '%1\$s'.",
        val noProfiles: String = "No AI profiles configured.",
    ) {
        companion object {
            fun fromContext(context: Context): Strings = Strings(
                listTitle = context.getString(R.string.ai_cmd_list_title),
                listHint = context.getString(R.string.ai_cmd_list_hint),
                switched = context.getString(R.string.ai_cmd_switched),
                ambiguous = context.getString(R.string.ai_cmd_ambiguous),
                notFound = context.getString(R.string.ai_cmd_not_found),
                switchFailed = context.getString(R.string.ai_cmd_switch_failed),
                noProfiles = context.getString(R.string.ai_cmd_no_profiles),
            )
        }
    }

    sealed interface Result {
        val text: String

        data class Listed(override val text: String) : Result
        data class Switched(val profile: ProviderProfile, override val text: String) : Result
        data class Ambiguous(val candidates: List<ProviderProfile>, override val text: String) : Result
        data class NotFound(override val text: String) : Result
    }

    /** Runs `/ai [query]`; blank [rest] lists models, otherwise switches. */
    fun execute(rest: String): Result {
        val query = rest.trim()
        if (query.isEmpty()) return Result.Listed(listModels())
        return switchModel(query)
    }

    /** Convenience wrapper returning the reply text for IM / chat rendering. */
    fun handle(rest: String): String = execute(rest).text

    /** Lists all saved profiles with the active one marked by `*`. */
    fun listModels(): String {
        profileRepo.ensureMigrated()
        val profiles = profileRepo.listProfiles()
        if (profiles.isEmpty()) return strings.noProfiles
        return buildListText(profiles, profileRepo.activeProfileName())
    }

    /** Resolves [rawQuery] to a profile and switches to it. */
    fun switchModel(rawQuery: String): Result {
        val query = rawQuery.trim()
        if (query.isEmpty()) return Result.Listed(listModels())

        profileRepo.ensureMigrated()
        val profiles = profileRepo.listProfiles()
        if (profiles.isEmpty()) return Result.NotFound(strings.noProfiles)

        // 1. Exact profile name wins even when another profile uses the same model.
        val exactName = profiles.firstOrNull { it.name.equals(query, ignoreCase = true) }
        if (exactName != null) return switchTo(exactName)

        // 2. Exact model name; ambiguous when several profiles share it.
        val exactModel = profiles.filter { it.model.equals(query, ignoreCase = true) }
        if (exactModel.size == 1) return switchTo(exactModel.first())
        if (exactModel.size > 1) return ambiguous(query, exactModel)

        // 3. Unique prefix match (name or model), then unique substring match.
        val prefixMatches = profiles
            .filter {
                it.name.startsWith(query, ignoreCase = true) ||
                    it.model.startsWith(query, ignoreCase = true)
            }
            .distinctBy { it.name }
        if (prefixMatches.size == 1) return switchTo(prefixMatches.first())
        if (prefixMatches.size > 1) return ambiguous(query, prefixMatches)

        val substringMatches = profiles
            .filter {
                it.name.contains(query, ignoreCase = true) ||
                    it.model.contains(query, ignoreCase = true)
            }
            .distinctBy { it.name }
        if (substringMatches.size == 1) return switchTo(substringMatches.first())
        if (substringMatches.size > 1) return ambiguous(query, substringMatches)

        return Result.NotFound(
            buildString {
                append(format(strings.notFound, query))
                append('\n')
                append(buildListText(profiles, profileRepo.activeProfileName()))
            }
        )
    }

    private fun switchTo(target: ProviderProfile): Result {
        if (!profileRepo.switchTo(target.name)) {
            return Result.NotFound(format(strings.switchFailed, target.name))
        }
        return Result.Switched(
            profile = target,
            text = format(
                strings.switched,
                target.name,
                providerLabel(target.provider),
                target.model,
            ),
        )
    }

    private fun ambiguous(query: String, candidates: List<ProviderProfile>): Result.Ambiguous {
        val names = candidates.joinToString(", ") { it.name }
        return Result.Ambiguous(
            candidates = candidates,
            text = format(strings.ambiguous, query, names),
        )
    }

    private fun buildListText(profiles: List<ProviderProfile>, activeName: String): String =
        buildString {
            append(strings.listTitle).append('\n')
            profiles.forEach { profile ->
                val marker = if (profile.name == activeName) "*" else " "
                append(marker)
                    .append(' ')
                    .append(profile.name)
                    .append(" (")
                    .append(profile.model.ifBlank { "—" })
                    .append(")\n")
            }
            append('\n').append(strings.listHint)
        }

    private fun providerLabel(provider: String): String = when (provider) {
        ConfigRepository.PROVIDER_ANTHROPIC -> "Anthropic"
        ConfigRepository.PROVIDER_OLLAMA -> "Ollama"
        ConfigRepository.PROVIDER_KIMI -> "Kimi"
        ConfigRepository.PROVIDER_DEEPSEEK -> "DeepSeek"
        ConfigRepository.PROVIDER_GLM -> "GLM"
        else -> provider.ifBlank { "OpenAI Compatible" }
    }

    private fun format(template: String, vararg args: Any?): String =
        java.lang.String.format(Locale.getDefault(), template, *args)
}
