package ai.sillygirl.acp

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.switchmaterial.SwitchMaterial
import ai.sillygirl.BaseActivity
import ai.sillygirl.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings screen for managing remote ACP servers (e.g. `agy acp` on a VPS).
 */
class AcpSettingsActivity : BaseActivity() {

    private lateinit var repository: AcpServerRepository
    private lateinit var adapter: AcpServerAdapter
    private lateinit var emptyView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_acp_settings)

        repository = AcpServerRepository(this)
        emptyView = findViewById(R.id.text_empty)
        adapter = AcpServerAdapter(
            onClick = { showActions(it) },
            onLongClick = { showActions(it) },
        )
        findViewById<RecyclerView>(R.id.recycler_acp_servers).apply {
            layoutManager = LinearLayoutManager(this@AcpSettingsActivity)
            adapter = this@AcpSettingsActivity.adapter
        }
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        val showThoughtsSwitch = findViewById<SwitchMaterial>(R.id.switch_show_thoughts)
        showThoughtsSwitch.isChecked = repository.showThoughts()
        showThoughtsSwitch.setOnCheckedChangeListener { _, isChecked ->
            repository.setShowThoughts(isChecked)
        }
        findViewById<View>(R.id.row_show_thoughts).setOnClickListener {
            showThoughtsSwitch.toggle()
        }
        findViewById<View>(R.id.btn_add_acp_server).setOnClickListener {
            if (!repository.canAdd()) {
                toast(getString(R.string.acp_limit_reached, AcpServerRepository.MAX_SERVERS))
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
        val servers = repository.load()
        adapter.submitList(servers)
        emptyView.visibility = if (servers.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showActions(server: AcpServerConfig) {
        val labels = arrayOf(
            getString(R.string.acp_open_console),
            getString(R.string.sub_agents_edit),
            getString(R.string.sub_agents_delete),
        )
        AlertDialog.Builder(this)
            .setTitle(server.name)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> {
                        repository.setActiveServerId(server.id)
                        startActivity(
                            Intent(this, AcpConsoleActivity::class.java)
                                .putExtra(AcpConsoleActivity.EXTRA_SERVER_ID, server.id)
                        )
                    }
                    1 -> showEditor(server)
                    2 -> confirmDelete(server)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(server: AcpServerConfig) {
        AlertDialog.Builder(this)
            .setTitle(R.string.acp_delete_confirm_title)
            .setMessage(getString(R.string.acp_delete_confirm_message, server.name))
            .setPositiveButton(R.string.sub_agents_delete) { _, _ ->
                repository.delete(server.id)
                load()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showEditor(existing: AcpServerConfig?) {
        val padding = (16 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
        }

        val nameInput = EditText(this).apply {
            hint = getString(R.string.acp_field_name)
            setSingleLine(true)
            setText(existing?.name.orEmpty())
            setSelection(text.length)
        }
        val descInput = EditText(this).apply {
            hint = getString(R.string.acp_field_description)
            minLines = 2
            maxLines = 3
            setText(existing?.description.orEmpty())
        }
        val urlInput = EditText(this).apply {
            hint = getString(R.string.sub_agents_acp_url_hint)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(existing?.url.orEmpty())
        }
        val tokenInput = EditText(this).apply {
            hint = getString(R.string.sub_agents_acp_token_hint)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(existing?.token.orEmpty())
        }
        val cwdInput = EditText(this).apply {
            hint = getString(R.string.sub_agents_acp_cwd_hint)
            setSingleLine(true)
            setText(existing?.cwd.orEmpty())
        }
        val instructionsInput = EditText(this).apply {
            hint = getString(R.string.sub_agents_instructions)
            minLines = 2
            maxLines = 5
            setText(existing?.instructions.orEmpty())
        }
        val autoApproveCheck = CheckBox(this).apply {
            text = getString(R.string.sub_agents_acp_auto_approve)
            isChecked = existing?.autoApprove ?: true
        }
        val allowMainAgentCheck = CheckBox(this).apply {
            text = getString(R.string.acp_field_allow_main_agent)
            isChecked = existing?.allowMainAgent ?: true
        }
        val allowSelfSignedCheck = CheckBox(this).apply {
            text = getString(R.string.acp_field_allow_self_signed)
            isChecked = existing?.allowSelfSignedCert ?: false
        }

        container.addView(nameInput)
        container.addView(descInput)
        container.addView(urlInput)
        container.addView(tokenInput)
        container.addView(cwdInput)
        container.addView(instructionsInput)
        container.addView(autoApproveCheck)
        container.addView(allowMainAgentCheck)
        container.addView(allowSelfSignedCheck)

        val scroll = ScrollView(this).apply { addView(container) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(
                if (existing == null) R.string.acp_add_server_title
                else R.string.acp_edit_server_title
            )
            .setView(scroll)
            .setPositiveButton(R.string.sub_agents_save, null)
            .setNeutralButton(R.string.sub_agents_acp_test, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            val testBtn = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            testBtn.setOnClickListener {
                val url = urlInput.text.toString().trim()
                val token = tokenInput.text.toString().trim()
                if (!url.startsWith("ws://") && !url.startsWith("wss://")) {
                    toast(getString(R.string.sub_agents_acp_url_required))
                    return@setOnClickListener
                }
                testBtn.isEnabled = false
                toast(getString(R.string.sub_agents_acp_testing))
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        AcpClient().testConnection(url, token, allowSelfSignedCheck.isChecked)
                    }
                    testBtn.isEnabled = true
                    toast(result.message)
                }
            }

            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameInput.text.toString().trim()
                val url = urlInput.text.toString().trim()
                if (name.isEmpty()) {
                    toast(getString(R.string.sub_agents_name_required))
                    return@setOnClickListener
                }
                if (repository.nameIsTaken(name, existing?.id)) {
                    toast(getString(R.string.sub_agents_name_taken))
                    return@setOnClickListener
                }
                if (!url.startsWith("ws://") && !url.startsWith("wss://")) {
                    toast(getString(R.string.sub_agents_acp_url_required))
                    return@setOnClickListener
                }
                val base = existing ?: AcpServerConfig(name = name, url = url)
                repository.upsert(
                    base.copy(
                        name = name,
                        description = descInput.text.toString().trim(),
                        url = url,
                        token = tokenInput.text.toString().trim(),
                        cwd = cwdInput.text.toString().trim(),
                        instructions = instructionsInput.text.toString().trim(),
                        autoApprove = autoApproveCheck.isChecked,
                        allowMainAgent = allowMainAgentCheck.isChecked,
                        allowSelfSignedCert = allowSelfSignedCheck.isChecked,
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

private class AcpServerAdapter(
    private val onClick: (AcpServerConfig) -> Unit,
    private val onLongClick: (AcpServerConfig) -> Unit,
) : RecyclerView.Adapter<AcpServerAdapter.ViewHolder>() {

    private val items = mutableListOf<AcpServerConfig>()

    fun submitList(servers: List<AcpServerConfig>) {
        items.clear()
        items.addAll(servers)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_sub_agent, parent, false)
        return ViewHolder(view, onClick, onLongClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    class ViewHolder(
        itemView: View,
        private val onClick: (AcpServerConfig) -> Unit,
        private val onLongClick: (AcpServerConfig) -> Unit,
    ) : RecyclerView.ViewHolder(itemView) {
        private val nameText: TextView = itemView.findViewById(R.id.text_name)
        private val descText: TextView = itemView.findViewById(R.id.text_description)
        private val metaText: TextView = itemView.findViewById(R.id.text_meta)
        private val badgeText: TextView = itemView.findViewById(R.id.text_badge)

        fun bind(server: AcpServerConfig) {
            val ctx = itemView.context
            nameText.text = server.name
            descText.text = server.description.ifBlank { server.displayHost() }
            badgeText.visibility = View.VISIBLE
            badgeText.text = if (server.allowMainAgent) {
                ctx.getString(R.string.acp_badge_delegate)
            } else {
                ctx.getString(R.string.sub_agents_badge_acp)
            }
            val approveLabel = if (server.autoApprove) {
                ctx.getString(R.string.acp_meta_auto_approve)
            } else {
                ctx.getString(R.string.acp_meta_manual_approve)
            }
            metaText.text = buildString {
                append(server.displayHost())
                append(" · ")
                append(approveLabel)
                if (server.allowSelfSignedCert) {
                    append(" · ")
                    append(ctx.getString(R.string.acp_meta_self_signed))
                }
            }
            itemView.setOnClickListener { onClick(server) }
            itemView.setOnLongClickListener {
                onLongClick(server)
                true
            }
        }
    }
}
