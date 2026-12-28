package ai.sillygirl.config

import android.content.Context
import androidx.annotation.MainThread

class ProfileRepository(private val config: ConfigRepository, context: Context) {

    companion object {
        private const val PREFS_NAME = "sillygirl_profiles"
        private const val KEY_PROFILES = "profiles_json"

        /** Built-in profiles seeded on first run. */
        const val DEFAULT_OLLAMA_PROFILE_NAME = "ollama"
        const val DEFAULT_DEEPSEEK_PROFILE_NAME = "DeepSeek"
        const val DEFAULT_GLM_PROFILE_NAME = "GLM"

        fun defaultsForProvider(provider: String): Pair<String, String> = when (provider) {
            ConfigRepository.PROVIDER_ANTHROPIC ->
                ConfigRepository.DEFAULT_ANTHROPIC_MODEL to ConfigRepository.DEFAULT_ANTHROPIC_BASE_URL
            ConfigRepository.PROVIDER_OLLAMA ->
                ConfigRepository.DEFAULT_OLLAMA_MODEL to ConfigRepository.DEFAULT_OLLAMA_BASE_URL
            ConfigRepository.PROVIDER_KIMI ->
                ConfigRepository.DEFAULT_KIMI_MODEL to ConfigRepository.DEFAULT_KIMI_BASE_URL
            ConfigRepository.PROVIDER_DEEPSEEK ->
                ConfigRepository.DEFAULT_DEEPSEEK_MODEL to ConfigRepository.DEFAULT_DEEPSEEK_BASE_URL
            ConfigRepository.PROVIDER_GLM ->
                ConfigRepository.DEFAULT_GLM_MODEL to ConfigRepository.DEFAULT_GLM_BASE_URL
            else -> ConfigRepository.DEFAULT_MODEL to ConfigRepository.DEFAULT_BASE_URL
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    constructor(context: Context) : this(ConfigRepository(context), context)

    fun listProfiles(): List<ProviderProfile> {
        val json = prefs.getString(KEY_PROFILES, "") ?: ""
        return ProviderProfile.fromJsonArray(json)
    }

    fun getProfile(name: String): ProviderProfile? =
        listProfiles().find { it.name == name }

    fun saveCurrentAsProfile(name: String) {
        val profile = ProviderProfile(
            name = name,
            provider = config.apiProvider,
            apiKey = config.apiKey,
            model = config.model,
            baseUrl = config.baseUrl
        )
        saveProfile(profile)
        config.activeProfileName = name
    }

    fun saveProfile(profile: ProviderProfile) {
        val profiles = listProfiles().toMutableList()
        val idx = profiles.indexOfFirst { it.name == profile.name }
        if (idx >= 0) profiles[idx] = profile else profiles.add(profile)
        persist(profiles)
    }

    /**
     * Create a new profile ([oldName] == null) or update/rename an existing one.
     * Returns false if [updated.name] is blank or collides with another profile.
     */
    @MainThread
    fun saveOrUpdateProfile(
        oldName: String?,
        updated: ProviderProfile,
        activate: Boolean = false,
    ): Boolean {
        val cleanName = updated.name.trim()
        if (cleanName.isEmpty()) return false
        val normalized = updated.copy(name = cleanName)

        val profiles = listProfiles().toMutableList()
        val collision = profiles.any { it.name == cleanName && it.name != oldName }
        if (collision) return false

        val oldIdx = if (oldName != null) profiles.indexOfFirst { it.name == oldName } else -1
        if (oldIdx >= 0) {
            profiles[oldIdx] = normalized
        } else {
            profiles.add(normalized)
        }
        persist(profiles)

        val wasActive = oldName != null && config.activeProfileName == oldName
        if (activate || wasActive) {
            config.applyProfile(
                normalized.provider,
                normalized.apiKey,
                normalized.model,
                normalized.baseUrl,
                normalized.name,
            )
        }
        return true
    }

    @MainThread
    fun duplicateProfile(sourceName: String): ProviderProfile? {
        val source = getProfile(sourceName) ?: return null
        val existing = listProfiles().map { it.name }.toSet()
        var idx = 2
        var candidate = "$sourceName ($idx)"
        while (candidate in existing) {
            idx++
            candidate = "$sourceName ($idx)"
        }
        val copy = source.copy(name = candidate)
        saveProfile(copy)
        return copy
    }

    @MainThread
    fun switchTo(name: String): Boolean {
        val target = getProfile(name) ?: return false
        val currentName = config.activeProfileName
        if (currentName.isNotEmpty()) {
            saveCurrentAsProfile(currentName)
        }
        config.applyProfile(target.provider, target.apiKey, target.model, target.baseUrl, name)
        return true
    }

    fun deleteProfile(name: String) {
        val profiles = listProfiles().toMutableList()
        profiles.removeAll { it.name == name }
        persist(profiles)
        if (config.activeProfileName == name) {
            if (profiles.isNotEmpty()) {
                switchTo(profiles.first().name)
            } else {
                config.activeProfileName = ""
                ensureMigrated()
            }
        }
    }

    fun generateProfileName(provider: String, model: String): String {
        val base = "${provider}/${model}".take(30)
        val existing = listProfiles().map { it.name }.toSet()
        if (base !in existing) return base
        var i = 2
        while ("$base ($i)" in existing) i++
        return "$base ($i)"
    }

    fun ensureMigrated() {
        if (config.activeProfileName.isEmpty()) {
            val name = generateProfileName(config.apiProvider, config.model)
            saveCurrentAsProfile(name)
        }
        addDefaultProfiles()
    }

    private fun addDefaultProfiles() {
        if (getProfile(DEFAULT_OLLAMA_PROFILE_NAME) == null) {
            saveProfile(ProviderProfile(
                name = DEFAULT_OLLAMA_PROFILE_NAME,
                provider = ConfigRepository.PROVIDER_OLLAMA,
                apiKey = "",
                model = ConfigRepository.DEFAULT_OLLAMA_MODEL,
                baseUrl = ConfigRepository.DEFAULT_OLLAMA_BASE_URL
            ))
        }
        if (getProfile(DEFAULT_DEEPSEEK_PROFILE_NAME) == null) {
            saveProfile(ProviderProfile(
                name = DEFAULT_DEEPSEEK_PROFILE_NAME,
                provider = ConfigRepository.PROVIDER_DEEPSEEK,
                apiKey = "",
                model = ConfigRepository.DEFAULT_DEEPSEEK_MODEL,
                baseUrl = ConfigRepository.DEFAULT_DEEPSEEK_BASE_URL
            ))
        }
        if (getProfile(DEFAULT_GLM_PROFILE_NAME) == null) {
            saveProfile(ProviderProfile(
                name = DEFAULT_GLM_PROFILE_NAME,
                provider = ConfigRepository.PROVIDER_GLM,
                apiKey = "",
                model = ConfigRepository.DEFAULT_GLM_MODEL,
                baseUrl = ConfigRepository.DEFAULT_GLM_BASE_URL
            ))
        }
    }

    /** Name of the currently active profile, or empty when none is selected. */
    fun activeProfileName(): String = config.activeProfileName

    private fun persist(profiles: List<ProviderProfile>) {
        prefs.edit().putString(KEY_PROFILES, ProviderProfile.toJsonArray(profiles)).apply()
    }
}
