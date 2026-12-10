package ai.sillygirl.ui

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import ai.sillygirl.config.SubAgentDefinition
import ai.sillygirl.config.SubAgentLimits
import ai.sillygirl.config.SubAgentRepository
import ai.sillygirl.config.SubAgentRoster

/**
 * Settings › Sub agents: the roster the main model can delegate to.
 *
 * A definition is just identity + instructions. The child always runs a
 * headless sandbox loop, so the editor does not need to expose model or tool
 * choices. The built-in "General Sub Agent" cannot be deleted; its name and
 * description are editable like any other field.
 */
class SubAgentsActivity : BaseActivity() {

    private lateinit var repository: SubAgentRepository
    private lateinit var adapter: SubAgentAdapter
    private lateinit var emptyView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sub_agents)

        repository = SubAgentRepository(this)
        emptyView = findViewById(R.id.text_empty)
        adapter = SubAgentAdapter(
            onClick = { showActions(it) },
            onLongClick = { showActions(it) },
        )
        findViewById<RecyclerView>(R.id.recycler_sub_agents).apply {
            layoutManager = LinearLayoutManager(this@SubAgentsActivity)
            adapter = this@SubAgentsActivity.adapter
        }
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_add_sub_agent).setOnClickListener {
            if (!repository.canAdd()) {
                toast(getString(R.string.sub_agents_limit_reached, SubAgentLimits.MAX_COUNT))
            } else {
                showEditor(null)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        val agents = repository.load()
        adapter.submitList(agents)
        emptyView.visibility = if (agents.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showActions(agent: SubAgentDefinition) {
        val labels = if (agent.isBuiltIn) {
            arrayOf(getString(R.string.sub_agents_edit))
        } else {
            arrayOf(
                getString(R.string.sub_agents_edit),
                getString(R.string.sub_agents_delete),
            )
        }
        AlertDialog.Builder(this)
            .setTitle(agent.name)
            .setItems(labels) { _, which ->
                if (which == 0) showEditor(agent) else confirmDelete(agent)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(agent: SubAgentDefinition) {
        if (agent.isBuiltIn) {
            toast(getString(R.string.sub_agents_delete_builtin))
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.sub_agents_delete_confirm_title)
            .setMessage(getString(R.string.sub_agents_delete_confirm_message, agent.name))
            .setPositiveButton(R.string.sub_agents_delete) { _, _ ->
                repository.delete(agent.id)
                load()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showEditor(existing: SubAgentDefinition?) {
        val padding = (16 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
        }

        val nameInput = EditText(this).apply {
            hint = getString(R.string.sub_agents_name)
            setSingleLine(true)
            setText(existing?.name.orEmpty())
            setSelection(text.length)
        }
        val descriptionInput = EditText(this).apply {
            hint = getString(R.string.sub_agents_description)
            minLines = 2
            maxLines = 4
            setText(existing?.description.orEmpty())
        }
        val instructionsInput = EditText(this).apply {
            hint = getString(R.string.sub_agents_instructions)
            minLines = 3
            maxLines = 8
            setText(existing?.instructions.orEmpty())
        }
        container.addView(nameInput)
        container.addView(descriptionInput)
        container.addView(instructionsInput)

        val dialog = AlertDialog.Builder(this)
            .setTitle(
                if (existing == null) R.string.sub_agents_add_title
                else R.string.sub_agents_edit_title
            )
            .setView(container)
            .setPositiveButton(R.string.sub_agents_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameInput.text.toString().trim()
                val description = descriptionInput.text.toString().trim()
                if (name.isEmpty()) {
                    toast(getString(R.string.sub_agents_name_required))
                    return@setOnClickListener
                }
                if (SubAgentRoster.nameIsTaken(name, repository.load(), existing?.id)) {
                    toast(getString(R.string.sub_agents_name_taken))
                    return@setOnClickListener
                }
                if (description.isEmpty()) {
                    toast(getString(R.string.sub_agents_description_required))
                    return@setOnClickListener
                }
                val base = existing ?: SubAgentDefinition(
                    name = name,
                    description = description,
                    sortOrder = repository.load().size,
                )
                repository.upsert(
                    base.copy(
                        name = name,
                        description = description,
                        instructions = instructionsInput.text.toString(),
                    )
                )
                dialog.dismiss()
                load()
            }
        }
        dialog.show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
