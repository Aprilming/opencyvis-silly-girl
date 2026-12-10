package ai.sillygirl.ui

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import ai.sillygirl.db.SkillEntity
import ai.sillygirl.db.SkillRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Skill management: list, search, enable/disable, import (file / URL / MinisSkills /
 * SkillHub) and delete. Skill files are shared with the sandbox, so installing one
 * here makes it immediately available at `/var/sillygirl/skills/<id>/`.
 */
class SkillsFragment : Fragment(R.layout.activity_skills) {

    companion object {
        private const val ARG_EMBEDDED = "embedded"

        fun newInstance(embedded: Boolean = false): SkillsFragment =
            SkillsFragment().apply {
                arguments = Bundle().apply { putBoolean(ARG_EMBEDDED, embedded) }
            }
    }

    fun triggerAdd() {
        if (::repository.isInitialized) showAddMenu()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var repository: SkillRepository
    private lateinit var adapter: SkillAdapter
    private lateinit var searchInput: EditText
    private lateinit var clearSearchBtn: View
    private lateinit var countText: TextView
    private lateinit var filtersScroll: View
    private lateinit var filtersContainer: LinearLayout
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyLayout: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySubtitle: TextView
    private var selectedSource: String? = null
    private var progressDialog: AlertDialog? = null

    private val openDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importFile(uri)
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        repository = SkillRepository(requireContext())
        if (arguments?.getBoolean(ARG_EMBEDDED, false) == true) {
            view.findViewById<View>(R.id.header_bar)?.visibility = View.GONE
        }
        searchInput = view.findViewById(R.id.edit_search)
        clearSearchBtn = view.findViewById(R.id.btn_clear_search)
        countText = view.findViewById(R.id.text_skill_count)
        filtersScroll = view.findViewById(R.id.scroll_filters)
        filtersContainer = view.findViewById(R.id.container_filters)
        recyclerView = view.findViewById(R.id.recycler_skills)
        emptyLayout = view.findViewById(R.id.layout_empty)
        emptyTitle = view.findViewById(R.id.text_empty)
        emptySubtitle = view.findViewById(R.id.text_empty_subtitle)

        adapter = SkillAdapter(
            onClick = { showDetail(it) },
            onLongClick = { showActions(it) },
            onToggle = { toggleSkill(it) }
        )

        recyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = this@SkillsFragment.adapter
        }
        attachSwipeActions()
        view.findViewById<View>(R.id.btn_back).setOnClickListener { activity?.finish() }
        view.findViewById<View>(R.id.btn_add_skill).setOnClickListener { showAddMenu() }
        clearSearchBtn.setOnClickListener { searchInput.text?.clear() }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clearSearchBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                loadSkills(refresh = false)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        loadSkills(refresh = true)
    }

    override fun onDestroyView() {
        dismissProgress()
        scope.cancel()
        super.onDestroyView()
    }

    // ── List ────────────────────────────────────────────────────────────

    private fun loadSkills(refresh: Boolean) {
        scope.launch {
            if (refresh) repository.refresh()
            val query = searchInput.text.toString()
            val all = repository.search(query)
            val sources = all.map { it.source }.distinct()
            if (selectedSource != null && selectedSource !in sources) {
                selectedSource = null
            }
            renderFilterPills(sources)

            val filtered = if (selectedSource == null) {
                all
            } else {
                all.filter { it.source == selectedSource }
            }

            if (filtered.isEmpty()) {
                countText.visibility = View.GONE
                recyclerView.visibility = View.GONE
                emptyLayout.visibility = View.VISIBLE
                val isFiltered = query.isNotBlank() || selectedSource != null
                emptyTitle.setText(if (isFiltered) R.string.skills_empty_search else R.string.skills_empty)
                emptySubtitle.visibility = if (isFiltered) View.GONE else View.VISIBLE
            } else {
                countText.text = getString(R.string.memory_count_format, filtered.size)
                countText.visibility = View.VISIBLE
                recyclerView.visibility = View.VISIBLE
                emptyLayout.visibility = View.GONE
            }
            adapter.submitList(filtered)
        }
    }

    private fun renderFilterPills(sources: List<String>) {
        if (sources.size <= 1) {
            filtersScroll.visibility = View.GONE
            return
        }
        filtersScroll.visibility = View.VISIBLE
        filtersContainer.removeAllViews()
        val dp = resources.displayMetrics.density
        val options = listOf<String?>(null) + sources
        options.forEach { source ->
            val isSelected = source == selectedSource
            val pill = TextView(requireContext()).apply {
                text = if (source == null) {
                    getString(R.string.memory_filter_all)
                } else {
                    sourceLabelForCode(source)
                }
                textSize = 12f
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                setBackgroundResource(R.drawable.bg_memory_pill)
                backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        requireContext(),
                        if (isSelected) R.color.home_primary else R.color.home_surface
                    )
                )
                setTextColor(
                    ContextCompat.getColor(
                        requireContext(),
                        if (isSelected) R.color.home_on_primary else R.color.home_on_surface_variant
                    )
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (8 * dp).toInt()
                }
                setOnClickListener {
                    selectedSource = source
                    loadSkills(refresh = false)
                }
            }
            filtersContainer.addView(pill)
        }
    }

    private fun attachSwipeActions() {
        val density = resources.displayMetrics.density
        val cornerRadius = 14f * density
        val textPadding = 20f * density
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * density
            isFakeBoldText = true
        }

        val callback = object : ItemTouchHelper.Callback() {
            override fun getMovementFlags(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ): Int {
                val skill = adapter.getItemAt(viewHolder.adapterPosition)
                val swipeFlags = if (skill != null && !repository.isBundled(skill)) {
                    ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
                } else {
                    ItemTouchHelper.RIGHT
                }
                return makeMovementFlags(0, swipeFlags)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.adapterPosition
                val skill = adapter.getItemAt(position) ?: return
                if (direction == ItemTouchHelper.LEFT) {
                    confirmDelete(skill) {
                        adapter.notifyItemChanged(position)
                    }
                } else {
                    toggleSkill(skill)
                }
            }

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX != 0f) {
                    val itemView = viewHolder.itemView
                    val skill = adapter.getItemAt(viewHolder.adapterPosition)
                    val rect = RectF(
                        itemView.left.toFloat(),
                        itemView.top.toFloat(),
                        itemView.right.toFloat(),
                        itemView.bottom.toFloat()
                    )

                    val label: String
                    if (dX < 0) {
                        bgPaint.color = ContextCompat.getColor(requireContext(), R.color.color_danger)
                        label = getString(R.string.memory_action_delete)
                    } else {
                        val isEnabled = skill?.enabled == true
                        bgPaint.color = ContextCompat.getColor(
                            requireContext(),
                            if (isEnabled) R.color.home_status_paused else R.color.home_status_running
                        )
                        label = getString(
                            if (isEnabled) R.string.memory_action_disable else R.string.memory_action_enable
                        )
                    }

                    c.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)

                    val textY = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
                    if (dX < 0) {
                        textPaint.textAlign = Paint.Align.RIGHT
                        c.drawText(label, rect.right - textPadding, textY, textPaint)
                    } else {
                        textPaint.textAlign = Paint.Align.LEFT
                        c.drawText(label, rect.left + textPadding, textY, textPaint)
                    }
                }
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(recyclerView)
    }

    private fun toggleSkill(skill: SkillEntity) {
        scope.launch {
            repository.setEnabled(skill, !skill.enabled)
            loadSkills(refresh = false)
        }
    }

    // ── Add / import ────────────────────────────────────────────────────

    private fun showAddMenu() {
        val options = arrayOf(
            getString(R.string.skills_import_file),
            getString(R.string.skills_import_url),
            getString(R.string.skills_browse_minis),
            getString(R.string.skills_browse_skillhub)
        )
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.skills_add_dialog_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openDocument.launch(arrayOf("*/*"))
                    1 -> showUrlDialog()
                    2 -> showMinisCatalog()
                    3 -> showSkillHubCatalog()
                }
            }
            .setNegativeButton(R.string.skills_cancel, null)
            .show()
    }

    private fun importFile(uri: Uri) {
        scope.launch {
            showProgress(getString(R.string.skills_importing))
            try {
                val bytes = withContext(Dispatchers.IO) {
                    runCatching {
                        requireContext().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }.getOrNull()
                }
                if (bytes == null) {
                    toast(getString(R.string.skills_file_read_failed))
                    return@launch
                }
                val result = runCatching {
                    if (isZip(bytes)) {
                        repository.importZip(bytes)
                    } else {
                        repository.importText(String(bytes, Charsets.UTF_8))
                    }
                }.getOrElse {
                    SkillRepository.ImportResult.Failure(it.message ?: "Import failed.")
                }
                handleImportResult(result)
            } finally {
                dismissProgress()
            }
        }
    }

    private fun showUrlDialog() {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.skills_import_url_hint)
            setSingleLine(true)
        }
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
            addView(input)
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.skills_import_url)
            .setView(container)
            .setPositiveButton(R.string.skills_import_action) { _, _ ->
                val url = input.text.toString().trim()
                if (url.isEmpty()) {
                    toast(getString(R.string.skills_url_required))
                    return@setPositiveButton
                }
                installFromUrl(url)
            }
            .setNegativeButton(R.string.skills_cancel, null)
            .show()
    }

    private fun showMinisCatalog() {
        scope.launch {
            showProgress(getString(R.string.skills_catalog_loading))
            val catalog = try {
                runCatching { repository.listMinisSkills() }
                    .getOrElse { SkillRepository.CatalogResult.Failure(it.message ?: "Network error.") }
            } finally {
                dismissProgress()
            }
            when (catalog) {
                is SkillRepository.CatalogResult.Failure ->
                    toast(getString(R.string.skills_catalog_failed, catalog.message))

                is SkillRepository.CatalogResult.Success -> {
                    if (catalog.entries.isEmpty()) {
                        toast(getString(R.string.skills_catalog_empty))
                        return@launch
                    }
                    val names = catalog.entries.map { it.name }.toTypedArray()
                    AlertDialog.Builder(requireContext())
                        .setTitle(R.string.skills_browse_minis)
                        .setItems(names) { _, which -> installFromUrl(catalog.entries[which].url) }
                        .setNegativeButton(R.string.skills_cancel, null)
                        .show()
                }
            }
        }
    }

    private fun showSkillHubCatalog() {
        scope.launch {
            showProgress(getString(R.string.skills_skillhub_loading))
            val catalog = try {
                runCatching { repository.listSkillHubSkills() }
                    .getOrElse {
                        SkillRepository.SkillHubCatalogResult.Failure(
                            it.message ?: "Network error."
                        )
                    }
            } finally {
                dismissProgress()
            }
            when (catalog) {
                is SkillRepository.SkillHubCatalogResult.Failure ->
                    toast(getString(R.string.skills_skillhub_failed, catalog.message))

                is SkillRepository.SkillHubCatalogResult.Success -> {
                    if (catalog.entries.isEmpty()) {
                        toast(getString(R.string.skills_catalog_empty))
                        return@launch
                    }
                    val nameCounts = catalog.entries.groupingBy { it.name }.eachCount()
                    val labels = catalog.entries
                        .map { entry ->
                            if ((nameCounts[entry.name] ?: 0) > 1) {
                                "${entry.name} · @${entry.namespace}"
                            } else {
                                entry.name
                            }
                        }
                        .toTypedArray()
                    AlertDialog.Builder(requireContext())
                        .setTitle(R.string.skills_browse_skillhub)
                        .setItems(labels) { _, which ->
                            installFromSkillHub(catalog.entries[which])
                        }
                        .setNegativeButton(R.string.skills_cancel, null)
                        .show()
                }
            }
        }
    }

    private fun installFromSkillHub(entry: SkillRepository.SkillHubEntry) {
        scope.launch {
            showProgress(getString(R.string.skills_importing))
            val result = try {
                runCatching {
                    repository.installFromSkillHub(entry.namespace, entry.slug, entry.version)
                }.getOrElse {
                    SkillRepository.ImportResult.Failure(it.message ?: "Import failed.")
                }
            } finally {
                dismissProgress()
            }
            handleImportResult(result)
        }
    }

    private fun installFromUrl(url: String) {
        scope.launch {
            showProgress(getString(R.string.skills_importing))
            val result = try {
                runCatching { repository.importFromUrl(url) }
                    .getOrElse { SkillRepository.ImportResult.Failure(it.message ?: "Import failed.") }
            } finally {
                dismissProgress()
            }
            handleImportResult(result)
        }
    }

    private fun handleImportResult(result: SkillRepository.ImportResult) {
        when (result) {
            is SkillRepository.ImportResult.Success -> {
                toast(getString(R.string.skills_import_success, result.skill.name))
                loadSkills(refresh = true)
            }

            is SkillRepository.ImportResult.Failure ->
                toast(getString(R.string.skills_import_failed, result.message))
        }
    }

    private fun isZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

    // ── Detail / actions ────────────────────────────────────────────────

    private fun showDetail(skill: SkillEntity) {
        scope.launch {
            val raw = repository.readSkillFile(skill) ?: getString(R.string.skills_read_failed)
            val message = buildString {
                if (skill.description.isNotBlank()) {
                    append(skill.description).append("\n\n")
                }
                append(getString(R.string.skills_detail_version, skill.version)).append("\n")
                append(getString(R.string.skills_detail_path, repository.guestDir(skill))).append("\n")
                append(getString(R.string.skills_detail_uses, skill.useCount)).append("\n")
                if (repository.isBundled(skill)) {
                    append(getString(R.string.skills_detail_builtin)).append("\n")
                }
                append("\n")
                append(getString(R.string.skills_detail_body)).append("\n\n")
                append(raw.take(4000))
            }
            AlertDialog.Builder(requireContext())
                .setTitle("${skill.name} · ${sourceLabel(skill)}")
                .setMessage(message)
                .setPositiveButton(R.string.skills_close, null)
                .show()
        }
    }

    private fun showActions(skill: SkillEntity) {
        val toggleLabel = getString(
            if (skill.enabled) R.string.memory_action_disable else R.string.memory_action_enable
        )
        val labels = if (repository.isBundled(skill)) {
            arrayOf(toggleLabel)
        } else {
            arrayOf(toggleLabel, getString(R.string.memory_action_delete))
        }
        AlertDialog.Builder(requireContext())
            .setTitle(skill.name)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> toggleSkill(skill)
                    1 -> confirmDelete(skill)
                }
            }
            .show()
    }

    private fun confirmDelete(skill: SkillEntity, onCancel: (() -> Unit)? = null) {
        if (repository.isBundled(skill)) {
            toast(getString(R.string.skills_delete_builtin))
            onCancel?.invoke()
            return
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.skills_delete_confirm_title)
            .setMessage(getString(R.string.skills_delete_confirm_message, skill.name))
            .setPositiveButton(R.string.memory_action_delete) { _, _ ->
                scope.launch {
                    if (!repository.delete(skill)) {
                        toast(getString(R.string.skills_delete_builtin))
                    }
                    loadSkills(refresh = false)
                }
            }
            .setNegativeButton(R.string.skills_cancel) { _, _ ->
                onCancel?.invoke()
            }
            .setOnCancelListener {
                onCancel?.invoke()
            }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ?.setTextColor(ContextCompat.getColor(requireContext(), R.color.color_danger))
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            ?.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_caption))
    }

    private fun sourceLabel(skill: SkillEntity): String = sourceLabelForCode(skill.source)

    private fun sourceLabelForCode(source: String): String = when (source) {
        SkillEntity.SOURCE_GITHUB -> getString(R.string.skills_source_github)
        SkillEntity.SOURCE_MINIS -> getString(R.string.skills_source_minis)
        SkillEntity.SOURCE_SKILLHUB -> getString(R.string.skills_source_skillhub)
        SkillEntity.SOURCE_BUNDLED -> getString(R.string.skills_source_bundled)
        else -> getString(R.string.skills_source_user)
    }

    private fun showProgress(message: String) {
        if (!isAdded || activity?.isFinishing == true || activity?.isDestroyed == true) return
        dismissProgress()
        val view = layoutInflater.inflate(R.layout.dialog_progress, null)
        view.findViewById<TextView>(R.id.text_progress).text = message
        progressDialog = AlertDialog.Builder(requireContext())
            .setView(view)
            .setCancelable(false)
            .show()
    }

    private fun dismissProgress() {
        val dialog = progressDialog ?: return
        progressDialog = null
        runCatching { dialog.dismiss() }
    }

    private fun toast(message: String) {
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
    }
}
