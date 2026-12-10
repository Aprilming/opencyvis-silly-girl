package ai.sillygirl.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.App
import ai.sillygirl.R
import ai.sillygirl.mcp.McpServerStore
import ai.sillygirl.mcp.McpServerStore.ServerConfig
import ai.sillygirl.mcp.McpServerStore.TransportType
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * MCP server management tab/screen: lists built-in & custom MCP servers,
 * supports enable/disable, add/edit/delete, and live HTTP tool probing.
 */
class McpFragment : Fragment(R.layout.fragment_mcp) {

    companion object {
        private const val ARG_EMBEDDED = "embedded"

        fun newInstance(embedded: Boolean = false): McpFragment =
            McpFragment().apply {
                arguments = Bundle().apply { putBoolean(ARG_EMBEDDED, embedded) }
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: McpServerStore
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyLayout: View
    private lateinit var adapter: McpAdapter
    private val items = mutableListOf<ServerConfig>()

    fun triggerAdd() {
        if (::store.isInitialized) showEditDialog(null)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        store = App.agentService?.getMcpServerStore() ?: McpServerStore(requireContext())
        if (arguments?.getBoolean(ARG_EMBEDDED, false) == true) {
            view.findViewById<View>(R.id.header_bar)?.visibility = View.GONE
        }
        view.findViewById<View>(R.id.btn_back)?.setOnClickListener { activity?.finish() }
        view.findViewById<View>(R.id.btn_add_mcp)?.setOnClickListener { showEditDialog(null) }

        recyclerView = view.findViewById(R.id.recycler_mcp)
        emptyLayout = view.findViewById(R.id.layout_empty)

        adapter = McpAdapter(
            items = items,
            onClick = { showServerDetail(it) },
            onToggle = { cfg, enabled -> toggleServer(cfg, enabled) }
        )
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        recyclerView.adapter = adapter
        reloadList()
    }

    override fun onResume() {
        super.onResume()
        if (::store.isInitialized) reloadList()
    }

    override fun onDestroyView() {
        scope.cancel()
        super.onDestroyView()
    }

    private fun reloadList() {
        items.clear()
        items.addAll(store.allServers())
        adapter.notifyDataSetChanged()
        val empty = items.isEmpty()
        emptyLayout.visibility = if (empty) View.VISIBLE else View.GONE
        recyclerView.visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun toggleServer(cfg: ServerConfig, enabled: Boolean) {
        if (cfg.builtin && cfg.name == McpServerStore.BUILTIN_BROWSER_NAME) {
            App.agentService?.setBuiltinBrowserMcpEnabled(enabled)
                ?: store.setEnabled(cfg.name, enabled)
        } else {
            store.setEnabled(cfg.name, enabled)
        }
        reloadList()
    }

    private fun showServerDetail(cfg: ServerConfig) {
        val details = buildString {
            append(if (cfg.transportType == TransportType.HTTP) "HTTP: ${cfg.url}" else "STDIO: ${cfg.command} ${cfg.args.joinToString(" ")}")
            if (cfg.note.isNotBlank()) append("\n\n${cfg.note}")
            if (cfg.cachedTools.isNotEmpty()) {
                append("\n\nTools (${cfg.cachedTools.size}):\n")
                append(cfg.cachedTools.joinToString(", "))
            }
        }
        val builder = AlertDialog.Builder(requireContext())
            .setTitle(cfg.name)
            .setMessage(details)
            .setNegativeButton(android.R.string.ok, null)

        if (cfg.transportType == TransportType.HTTP) {
            builder.setPositiveButton(R.string.mcp_test_connection) { _, _ ->
                probeHttpServer(cfg)
            }
        }
        if (!cfg.builtin) {
            builder.setNeutralButton(R.string.mcp_edit) { _, _ ->
                showEditDialog(cfg)
            }
        }
        builder.show()
    }

    private fun probeHttpServer(cfg: ServerConfig) {
        Toast.makeText(requireContext(), R.string.mcp_testing, Toast.LENGTH_SHORT).show()
        scope.launch {
            val result = store.testHttpConnection(cfg)
            if (!isAdded) return@launch
            result.onSuccess { tools ->
                reloadList()
                val preview = tools.take(8).joinToString(", ")
                Toast.makeText(
                    requireContext(),
                    getString(R.string.mcp_test_success, tools.size, preview),
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { err ->
                Toast.makeText(
                    requireContext(),
                    getString(R.string.mcp_test_failed, err.message ?: "unknown"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showEditDialog(existing: ServerConfig?) {
        val dialog = BottomSheetDialog(requireContext())
        val sheetView = LayoutInflater.from(requireContext())
            .inflate(R.layout.dialog_edit_mcp_server, null)

        val titleTv = sheetView.findViewById<TextView>(R.id.tv_mcp_sheet_title)
        val btnClose = sheetView.findViewById<View>(R.id.btn_mcp_sheet_close)
        val tabHttp = sheetView.findViewById<TextView>(R.id.tab_mcp_http)
        val tabStdio = sheetView.findViewById<TextView>(R.id.tab_mcp_stdio)
        val editName = sheetView.findViewById<EditText>(R.id.edit_mcp_name)
        val layoutHttp = sheetView.findViewById<View>(R.id.layout_mcp_http)
        val layoutStdio = sheetView.findViewById<View>(R.id.layout_mcp_stdio)
        val editUrl = sheetView.findViewById<EditText>(R.id.edit_mcp_url)
        val editHeaders = sheetView.findViewById<EditText>(R.id.edit_mcp_headers)
        val editCommand = sheetView.findViewById<EditText>(R.id.edit_mcp_command)
        val editArgs = sheetView.findViewById<EditText>(R.id.edit_mcp_args)
        val editNote = sheetView.findViewById<EditText>(R.id.edit_mcp_note)
        val btnSave = sheetView.findViewById<View>(R.id.btn_mcp_save)
        val btnDelete = sheetView.findViewById<View>(R.id.btn_mcp_delete)

        var isHttp = existing?.transportType != TransportType.STDIO

        fun selectTransport(http: Boolean) {
            isHttp = http
            layoutHttp.visibility = if (http) View.VISIBLE else View.GONE
            layoutStdio.visibility = if (http) View.GONE else View.VISIBLE

            if (http) {
                tabHttp.setBackgroundResource(R.drawable.bg_browser_tab_selected)
                tabHttp.setTextColor(ContextCompat.getColor(requireContext(), R.color.settings_accent))
                tabHttp.setTypeface(null, android.graphics.Typeface.BOLD)
                tabStdio.background = null
                tabStdio.setTextColor(ContextCompat.getColor(requireContext(), R.color.settings_summary))
                tabStdio.setTypeface(null, android.graphics.Typeface.NORMAL)
            } else {
                tabStdio.setBackgroundResource(R.drawable.bg_browser_tab_selected)
                tabStdio.setTextColor(ContextCompat.getColor(requireContext(), R.color.settings_accent))
                tabStdio.setTypeface(null, android.graphics.Typeface.BOLD)
                tabHttp.background = null
                tabHttp.setTextColor(ContextCompat.getColor(requireContext(), R.color.settings_summary))
                tabHttp.setTypeface(null, android.graphics.Typeface.NORMAL)
            }
        }

        tabHttp.setOnClickListener { selectTransport(true) }
        tabStdio.setOnClickListener { selectTransport(false) }
        btnClose.setOnClickListener { dialog.dismiss() }

        titleTv.setText(if (existing == null) R.string.mcp_add else R.string.mcp_edit)
        if (existing != null) {
            editName.setText(existing.name)
            editName.isEnabled = false
            editName.alpha = 0.6f
            editNote.setText(existing.note)
            if (existing.transportType == TransportType.HTTP) {
                editUrl.setText(existing.url)
                editHeaders.setText(existing.headers.entries.joinToString("\n") { "${it.key}: ${it.value}" })
            } else {
                editCommand.setText(existing.command)
                editArgs.setText(existing.args.joinToString(" "))
            }
            if (!existing.builtin) {
                btnDelete.visibility = View.VISIBLE
                btnDelete.setOnClickListener {
                    AlertDialog.Builder(requireContext())
                        .setMessage(getString(R.string.mcp_delete_confirm, existing.name))
                        .setPositiveButton(R.string.mcp_delete) { _, _ ->
                            store.deleteServer(existing.name)
                            reloadList()
                            dialog.dismiss()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
        selectTransport(isHttp)

        btnSave.setOnClickListener {
            val name = editName.text?.toString()?.trim().orEmpty()
            if (name.isEmpty()) {
                editName.requestFocus()
                return@setOnClickListener
            }
            val headers = parseHeaders(editHeaders.text?.toString().orEmpty())
            val args = editArgs.text?.toString()?.trim()
                ?.split(Regex("\\s+"))?.filter { it.isNotBlank() }.orEmpty()
            val cfg = ServerConfig(
                name = name,
                enabled = existing?.enabled ?: true,
                builtin = existing?.builtin ?: false,
                note = editNote.text?.toString()?.trim().orEmpty(),
                url = if (isHttp) editUrl.text?.toString()?.trim().orEmpty() else "",
                headers = if (isHttp) headers else emptyMap(),
                command = if (!isHttp) editCommand.text?.toString()?.trim().orEmpty() else "",
                args = if (!isHttp) args else emptyList(),
                cachedTools = existing?.cachedTools.orEmpty()
            )
            store.upsertServer(cfg)
            reloadList()
            dialog.dismiss()
        }

        dialog.setContentView(sheetView)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private fun parseHeaders(raw: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        for (line in raw.lines()) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    private class McpAdapter(
        private val items: List<ServerConfig>,
        private val onClick: (ServerConfig) -> Unit,
        private val onToggle: (ServerConfig, Boolean) -> Unit
    ) : RecyclerView.Adapter<McpAdapter.VH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_mcp_server, parent, false)
            return VH(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val ctx = holder.itemView.context
            holder.name.text = item.name
            holder.builtinBadge.visibility = if (item.builtin) View.VISIBLE else View.GONE
            holder.endpoint.text = if (item.transportType == TransportType.HTTP) {
                item.url
            } else {
                "${item.command} ${item.args.joinToString(" ")}".trim()
            }

            val isRunningBuiltin = item.builtin &&
                item.name == McpServerStore.BUILTIN_BROWSER_NAME &&
                App.agentService?.getBrowserMcpServer()?.isRunning == true
            holder.status.text = when {
                !item.enabled -> ctx.getString(R.string.mcp_status_disabled)
                isRunningBuiltin -> ctx.getString(R.string.mcp_status_running, item.cachedTools.size)
                item.cachedTools.isNotEmpty() -> ctx.getString(R.string.mcp_status_running, item.cachedTools.size)
                else -> ctx.getString(R.string.mcp_status_configured)
            }
            holder.status.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (item.enabled) R.color.settings_accent else R.color.settings_summary
                )
            )

            holder.toggle.setOnCheckedChangeListener(null)
            holder.toggle.isChecked = item.enabled
            holder.toggle.setOnCheckedChangeListener { _, checked ->
                onToggle(item, checked)
            }
            holder.itemView.setOnClickListener { onClick(item) }
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.tv_mcp_name)
            val builtinBadge: TextView = view.findViewById(R.id.tv_mcp_builtin_badge)
            val endpoint: TextView = view.findViewById(R.id.tv_mcp_endpoint)
            val status: TextView = view.findViewById(R.id.tv_mcp_status)
            val toggle: SwitchMaterial = view.findViewById(R.id.switch_mcp_enabled)
        }
    }
}
