package ai.sillygirl.ui

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.R
import ai.sillygirl.db.GlobalMemoryEntity
import ai.sillygirl.db.GlobalMemoryRepository
import com.google.android.material.chip.ChipGroup
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MemoryFragment : Fragment(R.layout.activity_memory) {

    companion object {
        private const val ARG_EMBEDDED = "embedded"

        fun newInstance(embedded: Boolean = false): MemoryFragment =
            MemoryFragment().apply {
                arguments = Bundle().apply { putBoolean(ARG_EMBEDDED, embedded) }
            }
    }

    fun triggerAdd() {
        if (::repository.isInitialized) showEditDialog(null)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var repository: GlobalMemoryRepository
    private lateinit var adapter: MemoryAdapter
    private lateinit var searchInput: EditText
    private lateinit var clearSearchBtn: View
    private lateinit var countText: TextView
    private lateinit var filtersScroll: View
    private lateinit var filtersContainer: android.widget.LinearLayout
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyLayout: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySubtitle: TextView
    private var selectedCategory: String? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        repository = GlobalMemoryRepository(requireContext())
        if (arguments?.getBoolean(ARG_EMBEDDED, false) == true) {
            view.findViewById<View>(R.id.header_bar)?.visibility = View.GONE
        }
        searchInput = view.findViewById(R.id.edit_search)
        clearSearchBtn = view.findViewById(R.id.btn_clear_search)
        countText = view.findViewById(R.id.text_memory_count)
        filtersScroll = view.findViewById(R.id.scroll_filters)
        filtersContainer = view.findViewById(R.id.container_filters)
        recyclerView = view.findViewById(R.id.recycler_memories)
        emptyLayout = view.findViewById(R.id.layout_empty)
        emptyTitle = view.findViewById(R.id.text_empty_title)
        emptySubtitle = view.findViewById(R.id.text_empty_subtitle)

        adapter = MemoryAdapter(
            onClick = { showEditDialog(it) },
            onLongClick = { showMemoryActions(it) }
        )

        recyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = this@MemoryFragment.adapter
        }
        attachSwipeActions()
        view.findViewById<View>(R.id.btn_back).setOnClickListener { activity?.finish() }
        view.findViewById<View>(R.id.btn_add_memory).setOnClickListener { showEditDialog(null) }
        clearSearchBtn.setOnClickListener { searchInput.text?.clear() }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clearSearchBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                loadMemories()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        loadMemories()
    }

    override fun onDestroyView() {
        scope.cancel()
        super.onDestroyView()
    }

    private fun loadMemories() {
        val query = searchInput.text.toString()
        scope.launch {
            val all = repository.search(query)
            val categories = all.map { it.category.trim() }.filter { it.isNotEmpty() }.distinct()
            if (selectedCategory != null && categories.none { it.equals(selectedCategory, ignoreCase = true) }) {
                selectedCategory = null
            }
            renderFilterPills(categories)

            val filtered = if (selectedCategory == null) {
                all
            } else {
                all.filter { it.category.trim().equals(selectedCategory, ignoreCase = true) }
            }

            if (filtered.isEmpty()) {
                countText.visibility = View.GONE
                recyclerView.visibility = View.GONE
                emptyLayout.visibility = View.VISIBLE
                val isFiltered = query.isNotBlank() || selectedCategory != null
                emptyTitle.setText(if (isFiltered) R.string.memory_empty_search else R.string.memory_empty_title)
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

    private fun renderFilterPills(categories: List<String>) {
        if (categories.isEmpty()) {
            filtersScroll.visibility = View.GONE
            return
        }
        filtersScroll.visibility = View.VISIBLE
        filtersContainer.removeAllViews()
        val dp = resources.displayMetrics.density
        val options = listOf<String?>(null) + categories
        options.forEach { category ->
            val isSelected = if (category == null) {
                selectedCategory == null
            } else {
                category.equals(selectedCategory, ignoreCase = true)
            }
            val pill = TextView(requireContext()).apply {
                text = category ?: getString(R.string.memory_filter_all)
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
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (8 * dp).toInt()
                }
                setOnClickListener {
                    selectedCategory = category
                    loadMemories()
                }
            }
            filtersContainer.addView(pill)
        }
    }

    private fun showEditDialog(memory: GlobalMemoryEntity?) {
        val dialogView = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_edit_memory, null)
        val metaText = dialogView.findViewById<TextView>(R.id.text_memory_meta)
        val keyLayout = dialogView.findViewById<TextInputLayout>(R.id.layout_memory_key)
        val keyInput = dialogView.findViewById<TextInputEditText>(R.id.edit_memory_key)
        val valueLayout = dialogView.findViewById<TextInputLayout>(R.id.layout_memory_value)
        val valueInput = dialogView.findViewById<TextInputEditText>(R.id.edit_memory_value)
        val categoryInput = dialogView.findViewById<TextInputEditText>(R.id.edit_memory_category)
        val presetsContainer = dialogView.findViewById<ChipGroup>(R.id.container_category_presets)
        val enabledRow = dialogView.findViewById<View>(R.id.row_memory_enabled)
        val enabledSwitch = dialogView.findViewById<SwitchMaterial>(R.id.switch_memory_enabled)

        enabledSwitch.thumbTintList = ColorStateList.valueOf(
            ContextCompat.getColor(requireContext(), R.color.settings_switch_thumb_on)
        )
        enabledSwitch.trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(
                ContextCompat.getColor(requireContext(), R.color.settings_switch_track_on),
                ContextCompat.getColor(requireContext(), R.color.settings_switch_track_off)
            )
        )

        if (memory != null) {
            val sourceLabel = when (memory.source) {
                GlobalMemoryEntity.SOURCE_AI -> getString(R.string.memory_source_ai)
                GlobalMemoryEntity.SOURCE_AUTO -> getString(R.string.memory_source_auto)
                else -> getString(R.string.memory_source_user)
            }
            val updated = DateFormat.format("yyyy-MM-dd HH:mm", memory.updatedAt)
            metaText.text = getString(R.string.memory_dialog_meta_format, sourceLabel, updated)
            metaText.visibility = View.VISIBLE

            keyInput.setText(memory.key)
            keyInput.isEnabled = false
            keyLayout.helperText = getString(R.string.memory_dialog_key_locked_helper)

            valueInput.setText(memory.value)
            categoryInput.setText(memory.category)

            enabledRow.visibility = View.VISIBLE
            enabledSwitch.isChecked = memory.enabled
            enabledRow.setOnClickListener { enabledSwitch.toggle() }
        }

        val presets = listOf(
            "profile" to R.string.memory_category_preset_profile,
            "preference" to R.string.memory_category_preset_preference,
            "workflow" to R.string.memory_category_preset_workflow,
            "fact" to R.string.memory_category_preset_fact
        )
        val dp = resources.displayMetrics.density
        presets.forEach { (value, labelRes) ->
            val pill = TextView(requireContext()).apply {
                text = getString(labelRes)
                textSize = 12f
                setTextColor(ContextCompat.getColor(requireContext(), R.color.on_surface_medium))
                setBackgroundResource(R.drawable.bg_input_field)
                setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    categoryInput.setText(value)
                    categoryInput.setSelection(value.length)
                }
            }
            presetsContainer.addView(pill)
        }

        keyInput.addTextChangedListener(clearErrorOnEdit(keyLayout))
        valueInput.addTextChangedListener(clearErrorOnEdit(valueLayout))

        val builder = AlertDialog.Builder(requireContext())
            .setTitle(if (memory == null) R.string.memory_dialog_add_title else R.string.memory_dialog_edit_title)
            .setView(dialogView)
            .setPositiveButton(R.string.memory_dialog_save, null)
            .setNegativeButton(R.string.memory_dialog_cancel, null)

        if (memory != null) {
            builder.setNeutralButton(R.string.memory_action_delete) { _, _ ->
                confirmDeleteMemory(memory)
            }
        }

        val dialog = builder.create()
        dialog.show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            ?.setTextColor(ContextCompat.getColor(requireContext(), R.color.dialog_action))
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
            ?.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_caption))
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
            ?.setTextColor(ContextCompat.getColor(requireContext(), R.color.color_danger))
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val key = keyInput.text?.toString()?.trim().orEmpty()
            val value = valueInput.text?.toString()?.trim().orEmpty()
            val category = categoryInput.text?.toString()?.trim().orEmpty()

            var hasError = false
            if (key.isEmpty()) {
                keyLayout.error = getString(R.string.memory_dialog_key_required)
                hasError = true
            }
            if (value.isEmpty()) {
                valueLayout.error = getString(R.string.memory_dialog_value_required)
                hasError = true
            }
            if (hasError) return@setOnClickListener

            scope.launch {
                if (memory == null) {
                    repository.upsert(key, value, category, GlobalMemoryEntity.SOURCE_USER)
                } else {
                    repository.update(
                        memory.copy(
                            value = value,
                            category = category,
                            source = GlobalMemoryEntity.SOURCE_USER,
                            enabled = enabledSwitch.isChecked
                        )
                    )
                }
                loadMemories()
                dialog.dismiss()
            }
        }
    }

    private fun attachSwipeActions() {
        val density = resources.displayMetrics.density
        val cornerRadius = 14f * density
        val textPadding = 20f * density
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * resources.displayMetrics.scaledDensity
            isFakeBoldText = true
        }

        val callback = object : ItemTouchHelper.SimpleCallback(
            0,
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.adapterPosition
                val memory = adapter.getItemAt(position) ?: return
                if (direction == ItemTouchHelper.LEFT) {
                    confirmDeleteMemory(memory) {
                        adapter.notifyItemChanged(position)
                    }
                } else {
                    scope.launch {
                        if (memory.enabled) {
                            repository.disable(memory.id)
                        } else {
                            repository.update(memory.copy(enabled = true))
                        }
                        loadMemories()
                    }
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
                    val pos = viewHolder.adapterPosition
                    val memory = adapter.getItemAt(pos)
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
                        val isEnabled = memory?.enabled == true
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

    private fun confirmDeleteMemory(memory: GlobalMemoryEntity, onCancel: (() -> Unit)? = null) {
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.memory_delete_confirm_title)
            .setMessage(getString(R.string.memory_delete_confirm_message, memory.key))
            .setPositiveButton(R.string.memory_action_delete) { _, _ ->
                scope.launch {
                    repository.delete(memory.id)
                    loadMemories()
                }
            }
            .setNegativeButton(R.string.memory_dialog_cancel) { _, _ ->
                onCancel?.invoke()
            }
            .setOnCancelListener {
                onCancel?.invoke()
            }
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            ?.setTextColor(ContextCompat.getColor(requireContext(), R.color.color_danger))
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
            ?.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_caption))
    }

    private fun showMemoryActions(memory: GlobalMemoryEntity) {
        val labels = arrayOf(
            if (memory.enabled) getString(R.string.memory_action_disable) else getString(R.string.memory_action_enable),
            getString(R.string.memory_action_delete)
        )
        AlertDialog.Builder(requireContext())
            .setTitle(memory.key)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> scope.launch {
                        if (memory.enabled) {
                            repository.disable(memory.id)
                        } else {
                            repository.update(memory.copy(enabled = true))
                        }
                        loadMemories()
                    }
                    1 -> confirmDeleteMemory(memory)
                }
            }
            .show()
    }

    private fun clearErrorOnEdit(layout: TextInputLayout): TextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            if (layout.error != null) layout.error = null
        }
        override fun afterTextChanged(s: Editable?) {}
    }
}
