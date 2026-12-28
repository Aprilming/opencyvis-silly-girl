package ai.sillygirl.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import androidx.core.content.ContextCompat
import ai.sillygirl.R
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.config.ProfileRepository
import ai.sillygirl.config.ProviderProfile
import ai.sillygirl.llm.ModelCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Full-screen iOS-style grouped form for creating or editing a [ProviderProfile].
 */
class AiProfileEditActivity : BaseActivity() {

    private lateinit var config: ConfigRepository
    private lateinit var profileRepo: ProfileRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var editingName: String? = null
    private var selectedProvider: String = ConfigRepository.PROVIDER_OPENAI
    private var keyVisible: Boolean = false

    private lateinit var nameInput: EditText
    private lateinit var urlInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var toggleKeyBtn: ImageButton
    private lateinit var fetchModelsBtn: TextView
    private lateinit var fetchStatus: TextView
    private lateinit var providerPills: Map<String, TextView>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_ai_profile_edit)

        config = ConfigRepository(this)
        profileRepo = ProfileRepository(config, this)

        editingName = intent.getStringExtra(EXTRA_PROFILE_NAME)
        val existing = editingName?.let { profileRepo.getProfile(it) }

        val titleView = findViewById<TextView>(R.id.text_title)
        val deleteBtn = findViewById<TextView>(R.id.btn_delete)
        val saveBtn = findViewById<TextView>(R.id.btn_save)

        nameInput = findViewById(R.id.input_name)
        urlInput = findViewById(R.id.input_base_url)
        keyInput = findViewById(R.id.input_api_key)
        modelInput = findViewById(R.id.input_model)
        toggleKeyBtn = findViewById(R.id.btn_toggle_key)
        fetchModelsBtn = findViewById(R.id.btn_fetch_models)
        fetchStatus = findViewById(R.id.text_fetch_status)

        providerPills = mapOf(
            ConfigRepository.PROVIDER_OPENAI to findViewById(R.id.pill_openai),
            ConfigRepository.PROVIDER_ANTHROPIC to findViewById(R.id.pill_anthropic),
            ConfigRepository.PROVIDER_OLLAMA to findViewById(R.id.pill_ollama),
            ConfigRepository.PROVIDER_KIMI to findViewById(R.id.pill_kimi),
            ConfigRepository.PROVIDER_DEEPSEEK to findViewById(R.id.pill_deepseek),
            ConfigRepository.PROVIDER_GLM to findViewById(R.id.pill_glm),
        )

        selectedProvider = existing?.provider ?: ConfigRepository.PROVIDER_OPENAI
        val (defModel, defUrl) = ProfileRepository.defaultsForProvider(selectedProvider)

        nameInput.setText(existing?.name.orEmpty())
        urlInput.setText(existing?.baseUrl ?: defUrl)
        keyInput.setText(existing?.apiKey.orEmpty())
        modelInput.setText(existing?.model ?: defModel)

        if (existing == null) {
            titleView.setText(R.string.ai_profiles_add)
            saveBtn.setText(R.string.ai_profiles_save_and_use)
            deleteBtn.visibility = View.GONE
        } else {
            titleView.setText(R.string.ai_profiles_edit_title)
            saveBtn.setText(R.string.ai_profiles_save)
            deleteBtn.visibility = View.VISIBLE
            deleteBtn.setOnClickListener { confirmDelete(existing) }
        }

        updateProviderPills()
        providerPills.forEach { (provider, view) ->
            view.setOnClickListener { onProviderSelected(provider) }
        }

        toggleKeyBtn.setOnClickListener {
            keyVisible = !keyVisible
            val sel = keyInput.selectionEnd
            keyInput.inputType = if (keyVisible) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            if (sel >= 0) keyInput.setSelection(sel.coerceAtMost(keyInput.text.length))
            toggleKeyBtn.setImageResource(
                if (keyVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility
            )
        }

        fetchModelsBtn.setOnClickListener { fetchModels() }
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        saveBtn.setOnClickListener { saveProfile() }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun onProviderSelected(provider: String) {
        if (selectedProvider == provider) return
        selectedProvider = provider
        updateProviderPills()

        val curModel = modelInput.text.toString().trim()
        val curUrl = urlInput.text.toString().trim()
        if (curModel.isEmpty() || curUrl.isEmpty() ||
            ConfigRepository.isDefaultModelOrUrl(curModel, curUrl)
        ) {
            val (newModel, newUrl) = ProfileRepository.defaultsForProvider(provider)
            if (curModel.isEmpty() || ConfigRepository.isDefaultModelOrUrl(curModel, curUrl)) {
                modelInput.setText(newModel)
            }
            if (curUrl.isEmpty() || ConfigRepository.isDefaultModelOrUrl(curModel, curUrl)) {
                urlInput.setText(newUrl)
            }
        }
    }

    private fun updateProviderPills() {
        val activeText = ContextCompat.getColor(this, R.color.settings_accent)
        val normalText = ContextCompat.getColor(this, R.color.settings_title)
        providerPills.forEach { (provider, view) ->
            val selected = provider == selectedProvider
            view.setBackgroundResource(
                if (selected) R.drawable.bg_ai_pill_selected else R.drawable.bg_ai_pill_unselected
            )
            view.setTextColor(if (selected) activeText else normalText)
        }
        keyInput.hint = if (selectedProvider == ConfigRepository.PROVIDER_OLLAMA) {
            getString(R.string.ai_profiles_key_optional)
        } else {
            getString(R.string.pref_api_key_title)
        }
    }

    private fun fetchModels() {
        val baseUrl = urlInput.text.toString().trim()
        val apiKey = keyInput.text.toString().trim()
        if (baseUrl.isEmpty()) {
            fetchStatus.visibility = View.VISIBLE
            fetchStatus.text = getString(R.string.pref_fetch_models_no_base_url)
            return
        }

        fetchModelsBtn.isEnabled = false
        fetchStatus.visibility = View.VISIBLE
        fetchStatus.text = getString(R.string.pref_fetch_models_loading)

        scope.launch {
            try {
                val models = ModelCatalog.fetch(selectedProvider, baseUrl, apiKey)
                if (isFinishing || isDestroyed) return@launch
                if (models.isEmpty()) {
                    fetchStatus.text = getString(R.string.pref_fetch_models_empty)
                } else {
                    fetchStatus.text = getString(R.string.pref_fetch_models_count, models.size)
                    AlertDialog.Builder(this@AiProfileEditActivity)
                        .setTitle(R.string.pref_fetch_models_title)
                        .setItems(models.toTypedArray()) { _, which ->
                            modelInput.setText(models[which])
                            modelInput.setSelection(modelInput.text.length)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    fetchStatus.text = getString(
                        R.string.pref_fetch_models_failed,
                        e.message ?: e.javaClass.simpleName,
                    )
                }
            } finally {
                fetchModelsBtn.isEnabled = true
            }
        }
    }

    private fun saveProfile() {
        val baseUrl = urlInput.text.toString().trim()
        val apiKey = keyInput.text.toString().trim()
        val model = modelInput.text.toString().trim()
        val rawName = nameInput.text.toString().trim()
        val finalName = if (rawName.isEmpty() && editingName == null) {
            profileRepo.generateProfileName(
                selectedProvider,
                model.ifEmpty { ProfileRepository.defaultsForProvider(selectedProvider).first },
            )
        } else {
            rawName
        }

        if (finalName.isEmpty()) {
            Toast.makeText(this, R.string.profile_name_empty, Toast.LENGTH_SHORT).show()
            return
        }

        val updated = ProviderProfile(
            name = finalName,
            provider = selectedProvider,
            apiKey = apiKey,
            model = model,
            baseUrl = baseUrl,
        )

        val saved = profileRepo.saveOrUpdateProfile(
            oldName = editingName,
            updated = updated,
            activate = editingName == null,
        )
        if (!saved) {
            Toast.makeText(this, getString(R.string.profile_name_exists, finalName), Toast.LENGTH_SHORT).show()
            return
        }

        Toast.makeText(this, getString(R.string.profile_saved, finalName), Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun confirmDelete(profile: ProviderProfile) {
        AlertDialog.Builder(this)
            .setTitle(R.string.ai_profiles_delete)
            .setMessage(getString(R.string.profile_delete_confirm, profile.name))
            .setPositiveButton(R.string.ai_profiles_delete) { _, _ ->
                profileRepo.deleteProfile(profile.name)
                Toast.makeText(this, getString(R.string.profile_deleted, profile.name), Toast.LENGTH_SHORT).show()
                finish()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        private const val EXTRA_PROFILE_NAME = "profile_name"

        fun newIntent(context: Context, profileName: String? = null): Intent =
            Intent(context, AiProfileEditActivity::class.java).apply {
                if (profileName != null) putExtra(EXTRA_PROFILE_NAME, profileName)
            }
    }
}
