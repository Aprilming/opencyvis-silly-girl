package ai.sillygirl.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.App
import ai.sillygirl.BaseActivity
import androidx.core.content.ContextCompat
import ai.sillygirl.R
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.db.ChatHistoryRepository
import ai.sillygirl.engine.metrics.ConversationMetrics
import ai.sillygirl.engine.metrics.ConversationMetricsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Context inspector opened by tapping the assistant name on the conversation
 * screen. Shows the token buckets, compression state, tool calls and the
 * timing split for the current (or last) run of a conversation.
 */
class ContextInspectorActivity : BaseActivity() {

    companion object {
        const val EXTRA_CONVERSATION_ID = "context_conversation_id"
        const val EXTRA_CONVERSATION_TITLE = "context_conversation_title"
        const val EXTRA_MODEL = "context_model"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var repository: ChatHistoryRepository
    private var conversationId: Long = -1L
    private var metrics: ConversationMetrics? = null
    private var refreshJob: Job? = null
    private var compactRequested: Boolean = false

    private lateinit var scrollContent: ScrollView
    private lateinit var emptyView: TextView
    private lateinit var cardTokens: View
    private lateinit var spaceAfterTokens: View
    private lateinit var cardTime: View
    private lateinit var spaceAfterTime: View
    private lateinit var spaceAfterCompression: View
    private lateinit var cardTools: View
    private lateinit var textMetricsNote: View
    private lateinit var btnCompactContext: TextView
    private lateinit var tokenDonut: MetricsDonutView
    private lateinit var timeDonut: MetricsDonutView
    private lateinit var tokenTotal: TextView
    private lateinit var timeTotal: TextView
    private lateinit var tokenCalls: TextView
    private lateinit var outputSpeed: TextView
    private lateinit var tokenCached: TextView
    private lateinit var tokenLegend: GridLayout
    private lateinit var timeLegend: GridLayout
    private lateinit var compressionContainer: LinearLayout
    private lateinit var toolsContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_context_inspector)

        @Suppress("DEPRECATION")
        window.statusBarColor = ContextCompat.getColor(this, R.color.home_background)
        @Suppress("DEPRECATION")
        window.navigationBarColor = ContextCompat.getColor(this, R.color.home_background)

        repository = ChatHistoryRepository(this)
        conversationId = intent.getLongExtra(EXTRA_CONVERSATION_ID, -1L)

        findViewById<ImageButton>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.text_title).text = getString(R.string.metrics_title)
        intent.getStringExtra(EXTRA_MODEL)?.takeIf { it.isNotBlank() }?.let {
            findViewById<TextView>(R.id.text_model).text = it
        }

        scrollContent = findViewById(R.id.scroll_content)
        emptyView = findViewById(R.id.text_empty)
        cardTokens = findViewById(R.id.card_tokens)
        spaceAfterTokens = findViewById(R.id.space_after_tokens)
        cardTime = findViewById(R.id.card_time)
        spaceAfterTime = findViewById(R.id.space_after_time)
        spaceAfterCompression = findViewById(R.id.space_after_compression)
        cardTools = findViewById(R.id.card_tools)
        textMetricsNote = findViewById(R.id.text_metrics_note)
        btnCompactContext = findViewById(R.id.btn_compact_context)
        tokenDonut = findViewById(R.id.donut_tokens)
        timeDonut = findViewById(R.id.donut_time)
        tokenTotal = findViewById(R.id.text_token_total)
        timeTotal = findViewById(R.id.text_time_total)
        tokenCalls = findViewById(R.id.text_token_calls)
        outputSpeed = findViewById(R.id.text_output_speed)
        tokenCached = findViewById(R.id.text_token_cached)
        tokenLegend = findViewById(R.id.grid_token_legend)
        timeLegend = findViewById(R.id.grid_time_legend)
        compressionContainer = findViewById(R.id.container_compression)
        toolsContainer = findViewById(R.id.container_tools)

        loadMetrics()
    }

    private fun loadMetrics() {
        scope.launch {
            val live = ConversationMetricsStore.get(conversationId)
            val stored = live ?: conversationId.takeIf { it > 0 }?.let {
                repository.getMetrics(it)
            }
            metrics = stored
            render()
            if (stored == null) return@launch

            // Keep the live view ticking once a second while the agent runs.
            refreshJob?.cancel()
            refreshJob = scope.launch {
                while (isActive) {
                    delay(1_000)
                    val current = ConversationMetricsStore.get(conversationId) ?: break
                    val prevCount = metrics?.compressions?.size ?: 0
                    val changed = current != metrics
                    metrics = current
                    if (current.compressions.size > prevCount) {
                        compactRequested = false
                    }
                    if (changed || current.running) render()
                    if (!current.running && !changed) break
                }
            }
        }
    }

    private fun render() {
        val m = metrics
        scrollContent.visibility = View.VISIBLE
        emptyView.visibility = View.GONE

        if (m == null) {
            cardTokens.visibility = View.GONE
            spaceAfterTokens.visibility = View.GONE
            cardTime.visibility = View.GONE
            spaceAfterTime.visibility = View.GONE
            spaceAfterCompression.visibility = View.GONE
            cardTools.visibility = View.GONE
            textMetricsNote.visibility = View.GONE
            renderCompression(null)
            return
        }

        cardTokens.visibility = View.VISIBLE
        spaceAfterTokens.visibility = View.VISIBLE
        cardTime.visibility = View.VISIBLE
        spaceAfterTime.visibility = View.VISIBLE
        spaceAfterCompression.visibility = View.VISIBLE
        cardTools.visibility = View.VISIBLE
        textMetricsNote.visibility = View.VISIBLE

        val now = System.currentTimeMillis()
        renderTokenCard(m)
        renderTimeCard(m, now)
        renderCompression(m)
        renderTools(m)
    }

    private fun renderTokenCard(m: ConversationMetrics) {
        val total = m.tokens.total
        val callNote = getString(R.string.metrics_calls, m.llmCalls) +
            if (m.running) " · ${getString(R.string.metrics_running)}" else ""
        tokenCalls.text = callNote
        tokenTotal.text = formatTokenValue(total)

        if (m.cachedTokens > 0L) {
            tokenCached.visibility = View.VISIBLE
            tokenCached.text = getString(
                R.string.metrics_cached,
                formatTokenValue(m.cachedTokens),
            )
        } else {
            tokenCached.visibility = View.GONE
        }

        val details = m.promptDetails
        val categories = listOf(
            Category(R.string.metrics_token_system_prompt, R.color.metrics_system_prompt, m.tokens.systemPrompt, details.systemPrompt),
            Category(R.string.metrics_token_tool_definitions, R.color.metrics_tool_definitions, m.tokens.toolDefinitions, details.toolDefinitions),
            Category(R.string.metrics_token_user_messages, R.color.metrics_user_messages, m.tokens.userMessages, details.userMessages),
            Category(R.string.metrics_token_injected, R.color.metrics_injected, m.tokens.injected, details.injected),
            Category(R.string.metrics_token_skill_injection, R.color.metrics_skill_injection, m.tokens.skillInjection, details.skillInjection),
            Category(R.string.metrics_token_assistant_messages, R.color.metrics_assistant_messages, m.tokens.assistantMessages, details.assistantMessages),
            Category(R.string.metrics_token_tool_results, R.color.metrics_tool_results, m.tokens.toolResults, details.toolResults),
            Category(R.string.metrics_token_output, R.color.metrics_output, m.tokens.output, details.output),
        )
        tokenDonut.setSlices(
            categories.mapNotNull { category ->
                if (category.value <= 0L) return@mapNotNull null
                MetricsDonutView.Slice(
                    category.value.toFloat(),
                    ContextCompat.getColor(this, category.colorRes),
                )
            }
        )
        populateLegend(tokenLegend, categories, total)
    }

    private fun renderTimeCard(m: ConversationMetrics, now: Long) {
        timeTotal.text = formatDuration(m.elapsedMs(now))
        val speed = m.outputTokensPerSecond()
        outputSpeed.text = if (speed > 0.0) {
            getString(R.string.metrics_output_speed, String.format(Locale.US, "%.0f", speed))
        } else {
            ""
        }

        val other = m.otherMs(now)
        val totalMs = m.elapsedMs(now)
        val toolDetail = buildToolExecutionDetail(m)
        val otherDetail = buildOtherOverheadDetail(m, other, totalMs)
        val categories = listOf(
            Category(R.string.metrics_time_model_wait, R.color.metrics_system_prompt, m.timing.modelWaitMs),
            Category(R.string.metrics_time_model_thinking, R.color.metrics_tool_definitions, m.timing.modelThinkingMs),
            Category(R.string.metrics_time_model_reply, R.color.metrics_user_messages, m.timing.modelReplyMs),
            Category(R.string.metrics_time_tool_args, R.color.metrics_injected, m.timing.toolArgsMs),
            Category(R.string.metrics_time_tool_execution, R.color.metrics_skill_injection, m.timing.toolExecutionMs, toolDetail),
            Category(R.string.metrics_time_other, R.color.metrics_output, other, otherDetail),
        )
        timeDonut.setSlices(
            categories.mapNotNull { category ->
                if (category.value <= 0L) return@mapNotNull null
                MetricsDonutView.Slice(
                    category.value.toFloat(),
                    ContextCompat.getColor(this, category.colorRes),
                )
            }
        )
        populateLegend(timeLegend, categories, totalMs, time = true)
    }

    private fun buildToolExecutionDetail(m: ConversationMetrics): String {
        if (m.tools.isEmpty()) return getString(R.string.metrics_time_detail_tools_empty)
        val totalToolMs = m.tools.sumOf { it.totalMs }.coerceAtLeast(m.timing.toolExecutionMs)
        return buildString {
            for (tool in m.tools.sortedByDescending { it.totalMs }) {
                val pct = if (totalToolMs <= 0L) 0.0 else tool.totalMs * 100.0 / totalToolMs
                val avgMs = if (tool.count <= 0) 0L else tool.totalMs / tool.count
                append(
                    getString(
                        R.string.metrics_time_detail_tool_line,
                        getString(ToolCallUi.titleRes(tool.name)),
                        tool.name,
                        tool.count,
                        formatDuration(tool.totalMs),
                        pct,
                        formatDuration(avgMs),
                    )
                )
                if (tool.failures > 0) {
                    append(" · ")
                    append(getString(R.string.metrics_tools_failures, tool.failures))
                }
                append('\n')
            }
        }.trimEnd()
    }

    private fun buildOtherOverheadDetail(
        m: ConversationMetrics,
        otherMs: Long,
        totalMs: Long,
    ): String {
        val otherPct = if (totalMs <= 0L) 0.0 else otherMs * 100.0 / totalMs
        val observe = m.timing.observeMs
        val encode = m.timing.encodeMs
        val settle = m.timing.settleWaitMs
        val userWait = m.timing.userWaitMs
        val accountedSub = (observe + encode + settle).coerceAtMost(otherMs)
        val remaining = (otherMs - accountedSub).coerceAtLeast(0L)

        fun line(labelRes: Int, ms: Long): String {
            val pct = if (totalMs <= 0L) 0.0 else ms * 100.0 / totalMs
            return "${getString(labelRes)}: ${formatDuration(ms)} (${String.format(Locale.getDefault(), "%.1f%%", pct)})"
        }

        return buildString {
            appendLine(getString(R.string.metrics_time_detail_summary, formatDuration(otherMs), otherPct))
            appendLine()
            appendLine(line(R.string.metrics_time_detail_observe, observe))
            appendLine(line(R.string.metrics_time_detail_encode, encode))
            appendLine(line(R.string.metrics_time_detail_settle, settle))
            if (userWait > 0L) {
                appendLine(line(R.string.metrics_time_detail_user_wait, userWait))
            }
            append(line(R.string.metrics_time_detail_unattributed, remaining))
        }.trimEnd()
    }

    private fun renderCompression(m: ConversationMetrics?) {
        compressionContainer.removeAllViews()
        val compressionEnabled = m?.compressionEnabled
            ?: ConfigRepository(this).contextCompressionEnabled
        updateCompactButton(compressionEnabled)

        addRow(
            compressionContainer,
            getString(R.string.metrics_compression_status),
            getString(
                if (compressionEnabled) R.string.metrics_compression_on
                else R.string.metrics_compression_off
            ),
            valueColor = if (compressionEnabled) R.color.home_status_running
            else R.color.home_on_surface_muted,
        )
        if (m == null) {
            addRow(
                compressionContainer,
                getString(R.string.metrics_compression_count),
                getString(R.string.metrics_compression_none),
                valueColor = R.color.home_on_surface_muted,
            )
            return
        }
        addRow(
            compressionContainer,
            getString(R.string.metrics_compression_count),
            if (m.compressions.isEmpty()) {
                getString(R.string.metrics_compression_none)
            } else {
                getString(R.string.metrics_compression_count_value, m.compressions.size)
            },
            valueColor = if (m.compressions.isEmpty()) R.color.home_on_surface_muted
            else R.color.home_primary,
        )

        if (m.contextLimitTokens > 0) {
            val percent = if (m.contextLimitTokens <= 0) 0
            else ((m.lastContextTokens.toLong() * 100) / m.contextLimitTokens)
                .toInt().coerceIn(0, 999)
            addRow(
                compressionContainer,
                getString(R.string.metrics_compression_usage),
                getString(
                    R.string.metrics_compression_usage_value,
                    formatTokenValue(m.lastContextTokens.toLong()),
                    formatTokenValue(m.contextLimitTokens.toLong()),
                    percent,
                ),
            )
        }

        if (m.compressions.isNotEmpty()) {
            val last = m.compressions.last()
            addRow(
                compressionContainer,
                getString(R.string.metrics_last_compressed),
                formatTimestamp(last.createdAt),
                dense = true,
            )
            val detail = TextView(this).apply {
                text = buildString {
                    append(
                        getString(
                            R.string.metrics_compression_block,
                            last.index,
                            last.sourceMessages,
                            formatTokenValue(last.sourceTokens.toLong()),
                            formatTokenValue(last.summaryTokens.toLong()),
                        )
                    )
                    if (last.fallback) {
                        append(" · ")
                        append(getString(R.string.metrics_compression_fallback))
                    }
                }
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@ContextInspectorActivity, R.color.home_on_surface_variant))
                includeFontPadding = false
                setPadding(0, dp(8), 0, 0)
            }
            compressionContainer.addView(detail)
        }
    }

    private fun updateCompactButton(compressionEnabled: Boolean) {
        val service = App.agentService
        val isRunningThisConversation = service != null &&
            conversationId > 0L &&
            service.currentConversationId == conversationId &&
            service.isBusy()
        if (!isRunningThisConversation) {
            compactRequested = false
        }
        btnCompactContext.text = getString(
            if (compactRequested) R.string.metrics_compression_requested
            else R.string.metrics_compression_compact_now
        )
        val activeColor = if (compressionEnabled && isRunningThisConversation && !compactRequested) {
            R.color.home_primary
        } else {
            R.color.home_on_surface_muted
        }
        btnCompactContext.setTextColor(ContextCompat.getColor(this, activeColor))
        btnCompactContext.setOnClickListener {
            if (!compressionEnabled) {
                Toast.makeText(this, R.string.input_tool_compact_disabled, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val currentService = App.agentService
            val engine = if (
                currentService != null &&
                conversationId > 0L &&
                currentService.currentConversationId == conversationId &&
                currentService.isBusy()
            ) {
                currentService.getEngine()
            } else {
                null
            }
            if (engine?.requestContextCompression() == true) {
                compactRequested = true
                updateCompactButton(true)
                Toast.makeText(this, R.string.input_tool_compact_requested, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, R.string.metrics_compression_idle_hint, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun renderTools(m: ConversationMetrics) {
        toolsContainer.removeAllViews()
        if (m.tools.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.metrics_tools_empty)
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@ContextInspectorActivity, R.color.home_on_surface_muted))
                includeFontPadding = false
                setPadding(0, dp(10), 0, 0)
            }
            toolsContainer.addView(empty)
            return
        }

        for (tool in m.tools.sortedByDescending { it.totalMs }) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, dp(9))
            }
            val icon = android.widget.ImageView(this).apply {
                setImageResource(ToolCallUi.iconRes(tool.name))
                imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        this@ContextInspectorActivity,
                        if (tool.failures > 0) R.color.home_status_error else R.color.home_surface_variant
                    )
                )
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            }
            val textColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(10) }
            }
            val title = TextView(this).apply {
                text = getString(ToolCallUi.titleRes(tool.name))
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@ContextInspectorActivity, R.color.home_on_surface))
                includeFontPadding = false
            }
            val detail = TextView(this).apply {
                text = getString(
                    R.string.metrics_tools_summary,
                    tool.count,
                    formatDuration(tool.totalMs),
                ) + if (tool.failures > 0) {
                    " · " + getString(R.string.metrics_tools_failures, tool.failures)
                } else ""
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@ContextInspectorActivity, R.color.home_on_surface_muted))
                includeFontPadding = false
                setPadding(0, dp(2), 0, 0)
            }
            textColumn.addView(title)
            textColumn.addView(detail)
            row.addView(icon)
            row.addView(textColumn)
            toolsContainer.addView(row)
        }
    }

    private fun populateLegend(
        grid: GridLayout,
        categories: List<Category>,
        total: Long,
        time: Boolean = false,
    ) {
        grid.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (category in categories) {
            val cell = inflater.inflate(R.layout.item_metrics_legend, grid, false)
            val dot = cell.findViewById<View>(R.id.legend_dot)
            val label = cell.findViewById<TextView>(R.id.legend_label)
            val value = cell.findViewById<TextView>(R.id.legend_value)

            dot.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, category.colorRes)
            )
            label.text = getString(category.labelRes)
            val percent = if (total <= 0L) 0.0 else category.value * 100.0 / total
            val amount = if (time) formatDuration(category.value) else formatTokenValue(category.value)
            value.text = String.format(Locale.getDefault(), "%.1f%% · %s", percent, amount)

            if (!time || category.detail.isNotBlank()) {
                // Token buckets and detailed timing buckets can be opened to
                // inspect the underlying breakdown.
                cell.isClickable = true
                cell.isFocusable = true
                cell.contentDescription = getString(
                    R.string.metrics_detail_cd,
                    getString(category.labelRes),
                )
                val ripple = android.util.TypedValue()
                if (theme.resolveAttribute(
                        android.R.attr.selectableItemBackground, ripple, true
                    )
                ) {
                    cell.foreground = ContextCompat.getDrawable(this, ripple.resourceId)
                }
                cell.setOnClickListener { showCategoryDetail(category, isTime = time) }
            }

            grid.addView(cell)
        }
    }

    private fun showCategoryDetail(category: Category, isTime: Boolean = false) {
        val title = getString(category.labelRes)
        val body = category.detail.ifBlank { getString(R.string.metrics_detail_empty) }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
        }
        if (!isTime && category.detail.isNotBlank()) {
            container.addView(TextView(this).apply {
                text = getString(R.string.metrics_detail_latest)
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@ContextInspectorActivity, R.color.home_on_surface_muted))
                includeFontPadding = false
                setPadding(0, 0, 0, dp(8))
            })
        }
        val bodyView = TextView(this).apply {
            text = body
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(this@ContextInspectorActivity, R.color.home_on_surface))
            setTextIsSelectable(true)
            includeFontPadding = false
        }
        val scroll = ScrollView(this).apply { addView(bodyView) }
        container.addView(scroll)

        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(R.string.metrics_detail_copy) { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(title, body))
                android.widget.Toast.makeText(
                    this, R.string.metrics_detail_copied, android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            // Fit short sections snugly, cap long ones so the buttons stay visible.
            bodyView.post {
                val maxHeight = (resources.displayMetrics.heightPixels * 0.55f).toInt()
                val height = bodyView.height.coerceAtMost(maxHeight)
                    .coerceAtLeast(dp(40))
                scroll.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    height,
                )
            }
        }
        dialog.show()
    }

    private fun addRow(
        container: LinearLayout,
        label: String,
        value: String,
        valueColor: Int = R.color.home_on_surface,
        dense: Boolean = false,
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, if (dense) dp(8) else dp(7), 0, 0)
        }
        val labelView = TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@ContextInspectorActivity, R.color.home_on_surface_variant))
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valueView = TextView(this).apply {
            text = value
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@ContextInspectorActivity, valueColor))
            includeFontPadding = false
            gravity = android.view.Gravity.END
        }
        row.addView(labelView)
        row.addView(valueView)
        container.addView(row)
    }

    private data class Category(
        val labelRes: Int,
        val colorRes: Int,
        val value: Long,
        val detail: String = "",
    )

    private fun formatTokenValue(value: Long): String {
        val abs = kotlin.math.abs(value)
        return when {
            abs >= 1_000_000_000 -> String.format(Locale.US, "%.1fB", value / 1_000_000_000.0)
            abs >= 1_000_000 -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
            abs >= 1_000 -> String.format(Locale.US, "%.1fK", value / 1_000.0)
            else -> value.toString()
        }
    }

    private fun formatDuration(milliseconds: Long): String {
        val ms = milliseconds.coerceAtLeast(0L)
        return when {
            ms < 1_000L -> "${ms}ms"
            ms < 60_000L -> String.format(Locale.US, "%.1fs", ms / 1000.0)
            ms < 3_600_000L -> {
                val minutes = ms / 60_000L
                val seconds = (ms % 60_000L) / 1_000L
                "${minutes}m ${seconds}s"
            }
            else -> {
                val hours = ms / 3_600_000L
                val minutes = (ms % 3_600_000L) / 60_000L
                "${hours}h ${minutes}m"
            }
        }
    }

    private fun formatTimestamp(timestamp: Long): String =
        if (timestamp <= 0L) "" else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            .format(Date(timestamp))

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        refreshJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
