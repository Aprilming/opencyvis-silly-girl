package ai.sillygirl.ui

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.config.ProfileRepository
import ai.sillygirl.config.ProviderProfile
import ai.sillygirl.config.ReasoningEffort

/**
 * Settings › AI Providers: card-based list for switching, creating, editing,
 * duplicating, and deleting provider profiles, plus global execution parameters.
 */
class AiProfilesActivity : BaseActivity() {

    private lateinit var config: ConfigRepository
    private lateinit var profileRepo: ProfileRepository
    private lateinit var adapter: AiProfileAdapter
    private lateinit var emptyView: TextView
    private lateinit var maxStepsValueView: TextView
    private lateinit var reasoningPills: Map<ReasoningEffort, TextView>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_ai_profiles)

        config = ConfigRepository(this)
        profileRepo = ProfileRepository(config, this)
        profileRepo.ensureMigrated()

        emptyView = findViewById(R.id.text_empty)
        adapter = AiProfileAdapter(
            onSelect = { profile -> handleCardTap(profile) },
            onEdit = { profile -> openEditor(profile) },
            onMore = { anchor, profile -> showMoreMenu(anchor, profile) },
        )

        findViewById<RecyclerView>(R.id.recycler_profiles).apply {
            layoutManager = LinearLayoutManager(this@AiProfilesActivity)
            adapter = this@AiProfilesActivity.adapter
        }

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_add_profile).setOnClickListener { openEditor(null) }

        setupExecutionParams()
    }

    override fun onResume() {
        super.onResume()
        load()
        refreshExecutionParams()
    }

    private fun load() {
        val profiles = profileRepo.listProfiles()
        adapter.submitList(profiles, config.activeProfileName)
        emptyView.visibility = if (profiles.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun setupExecutionParams() {
        maxStepsValueView = findViewById(R.id.text_max_steps_value)
        findViewById<View>(R.id.row_max_steps).setOnClickListener { showMaxStepsDialog() }

        val entries = resources.getStringArray(R.array.reasoning_effort_entries)
        reasoningPills = mapOf(
            ReasoningEffort.OFF to findViewById(R.id.pill_reasoning_off),
            ReasoningEffort.LOW to findViewById(R.id.pill_reasoning_low),
            ReasoningEffort.MEDIUM to findViewById(R.id.pill_reasoning_medium),
            ReasoningEffort.HIGH to findViewById(R.id.pill_reasoning_high),
        )
        listOf(
            ReasoningEffort.OFF,
            ReasoningEffort.LOW,
            ReasoningEffort.MEDIUM,
            ReasoningEffort.HIGH,
        ).forEachIndexed { index, effort ->
            val pill = reasoningPills.getValue(effort)
            pill.text = entries.getOrElse(index) { effort.storageValue }
            pill.setOnClickListener {
                config.reasoningEffort = effort
                refreshReasoningPills()
            }
        }

        refreshExecutionParams()
    }

    private fun refreshExecutionParams() {
        maxStepsValueView.text = config.maxSteps.toString()
        refreshReasoningPills()
    }

    private fun refreshReasoningPills() {
        val current = config.reasoningEffort
        val activeText = ContextCompat.getColor(this, R.color.settings_accent)
        val normalText = ContextCompat.getColor(this, R.color.settings_title)
        reasoningPills.forEach { (effort, pill) ->
            val selected = effort == current
            pill.setBackgroundResource(
                if (selected) R.drawable.bg_ai_pill_selected else R.drawable.bg_ai_pill_unselected
            )
            pill.setTextColor(if (selected) activeText else normalText)
        }
    }

    private fun showMaxStepsDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(config.maxSteps.toString())
            selectAll()
            setPadding(60, 40, 60, 20)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_max_steps_title)
            .setMessage(R.string.pref_max_steps_summary)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val parsed = input.text.toString().trim().toIntOrNull()
                    ?: ConfigRepository.DEFAULT_MAX_STEPS
                val clamped = maxOf(1, parsed)
                config.maxSteps = clamped
                maxStepsValueView.text = clamped.toString()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun handleCardTap(profile: ProviderProfile) {
        if (profile.name == config.activeProfileName) {
            openEditor(profile)
        } else {
            switchToProfile(profile.name)
        }
    }

    private fun openEditor(profile: ProviderProfile?) {
        startActivity(AiProfileEditActivity.newIntent(this, profile?.name))
    }

    private fun switchToProfile(name: String) {
        if (profileRepo.switchTo(name)) {
            load()
            Toast.makeText(this, getString(R.string.profile_switched, name), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showMoreMenu(anchor: View, profile: ProviderProfile) {
        val popup = PopupMenu(this, anchor)
        val isActive = profile.name == config.activeProfileName
        var order = 0
        if (!isActive) {
            popup.menu.add(0, MENU_USE, order++, R.string.ai_profiles_set_active)
        }
        popup.menu.add(0, MENU_EDIT, order++, R.string.ai_profiles_edit)
        popup.menu.add(0, MENU_DUPLICATE, order++, R.string.ai_profiles_duplicate)
        popup.menu.add(0, MENU_DELETE, order, R.string.ai_profiles_delete)

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_USE -> switchToProfile(profile.name)
                MENU_EDIT -> openEditor(profile)
                MENU_DUPLICATE -> {
                    val copy = profileRepo.duplicateProfile(profile.name)
                    if (copy != null) {
                        load()
                        Toast.makeText(
                            this,
                            getString(R.string.ai_profiles_duplicated, copy.name),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                MENU_DELETE -> confirmDelete(profile)
            }
            true
        }
        popup.show()
    }

    private fun confirmDelete(profile: ProviderProfile) {
        AlertDialog.Builder(this)
            .setTitle(R.string.ai_profiles_delete)
            .setMessage(getString(R.string.profile_delete_confirm, profile.name))
            .setPositiveButton(R.string.ai_profiles_delete) { _, _ ->
                profileRepo.deleteProfile(profile.name)
                load()
                Toast.makeText(
                    this,
                    getString(R.string.profile_deleted, profile.name),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        private const val MENU_USE = 1
        private const val MENU_EDIT = 2
        private const val MENU_DUPLICATE = 3
        private const val MENU_DELETE = 4
    }
}
