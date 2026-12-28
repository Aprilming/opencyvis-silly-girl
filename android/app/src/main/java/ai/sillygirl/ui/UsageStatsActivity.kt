package ai.sillygirl.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import ai.sillygirl.BaseActivity
import ai.sillygirl.R
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.db.AppDatabase
import ai.sillygirl.llm.DeepSeekBalanceClient
import ai.sillygirl.llm.GlmQuota
import ai.sillygirl.llm.GlmQuotaClient
import ai.sillygirl.llm.GlmQuotaLimit
import ai.sillygirl.llm.ModelUsageSummary
import ai.sillygirl.llm.UsageStatsAggregator
import ai.sillygirl.llm.UsageSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Spending and usage statistics across local LLM calls. Mirrors the visual
 * language of [ContextInspectorActivity] and supports preset/custom ranges.
 */
class UsageStatsActivity : BaseActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private data class RangePreset(val labelRes: Int, val durationMs: Long)

    private val presets = listOf(
        RangePreset(R.string.usage_range_1h, 1L * 3_600_000L),
        RangePreset(R.string.usage_range_6h, 6L * 3_600_000L),
        RangePreset(R.string.usage_range_12h, 12L * 3_600_000L),
        RangePreset(R.string.usage_range_24h, 24L * 3_600_000L),
        RangePreset(R.string.usage_range_2d, 2L * 86_400_000L),
        RangePreset(R.string.usage_range_4d, 4L * 86_400_000L),
        RangePreset(R.string.usage_range_7d, 7L * 86_400_000L),
    )

    private lateinit var config: ConfigRepository
    private lateinit var chipContainer: LinearLayout
    private lateinit var rangeLabel: TextView
    private lateinit var costView: TextView
    private lateinit var costNote: TextView
    private lateinit var totalTokensView: TextView
    private lateinit var inputTokensView: TextView
    private lateinit var cacheHitView: TextView
    private lateinit var cacheMissView: TextView
    private lateinit var outputTokensView: TextView
    private lateinit var callsView: TextView
    private lateinit var modelsContainer: LinearLayout
    private lateinit var modelsEmpty: TextView
    private lateinit var balanceView: TextView
    private lateinit var quotaCard: View
    private lateinit var quotaLevelView: TextView
    private lateinit var quota5hView: TextView
    private lateinit var quotaWeeklyView: TextView
    private lateinit var quotaMonthlyView: TextView

    private val presetChips = mutableListOf<TextView>()
    private var customChip: TextView? = null
    private var selectedPreset = 3 // 24h
    private var customSelected = false
    private var customStartMs = 0L
    private var customEndMs = 0L
    private var loadJob: Job? = null
    private var balanceJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_usage_stats)

        @Suppress("DEPRECATION")
        window.statusBarColor = ContextCompat.getColor(this, R.color.home_background)
        @Suppress("DEPRECATION")
        window.navigationBarColor = ContextCompat.getColor(this, R.color.home_background)

        config = ConfigRepository(this)
        findViewById<ImageButton>(R.id.btn_back).setOnClickListener { finish() }
        chipContainer = findViewById(R.id.container_range_chips)
        rangeLabel = findViewById(R.id.text_range_label)
        costView = findViewById(R.id.text_cost)
        costNote = findViewById(R.id.text_cost_note)
        totalTokensView = findViewById(R.id.text_total_tokens)
        inputTokensView = findViewById(R.id.text_input_tokens)
        cacheHitView = findViewById(R.id.text_cache_hit)
        cacheMissView = findViewById(R.id.text_cache_miss)
        outputTokensView = findViewById(R.id.text_output_tokens)
        callsView = findViewById(R.id.text_calls)
        modelsContainer = findViewById(R.id.container_models)
        modelsEmpty = findViewById(R.id.text_models_empty)
        balanceView = findViewById(R.id.text_balance)
        quotaCard = findViewById(R.id.card_quota)
        quotaLevelView = findViewById(R.id.text_quota_level)
        quota5hView = findViewById(R.id.text_quota_5h)
        quotaWeeklyView = findViewById(R.id.text_quota_weekly)
        quotaMonthlyView = findViewById(R.id.text_quota_monthly)

        buildRangeChips()
    }

    override fun onResume() {
        super.onResume()
        loadStats()
        refreshBalance()
    }

    // ── Range selector ──────────────────────────────────────────────────

    private fun buildRangeChips() {
        chipContainer.removeAllViews()
        presetChips.clear()
        presets.forEachIndexed { index, preset ->
            val chip = makeChip(getString(preset.labelRes))
            chip.setOnClickListener {
                selectedPreset = index
                customSelected = false
                updateChipSelection()
                loadStats()
            }
            presetChips.add(chip)
            chipContainer.addView(chip)
        }
        val custom = makeChip(getString(R.string.usage_range_custom))
        custom.setOnClickListener { startCustomRange() }
        customChip = custom
        chipContainer.addView(custom)
        updateChipSelection()
    }

    private fun makeChip(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 13f
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        minHeight = dp(36)
        setPadding(dp(12), 0, dp(12), 0)
        isClickable = true
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(36)
        ).apply { marginEnd = dp(8) }
    }

    private fun updateChipSelection() {
        presetChips.forEachIndexed { index, chip ->
            styleChip(chip, !customSelected && index == selectedPreset)
        }
        customChip?.let { styleChip(it, customSelected) }
    }

    private fun styleChip(chip: TextView, selected: Boolean) {
        chip.background = ContextCompat.getDrawable(
            this,
            if (selected) R.drawable.bg_home_permission_chip else R.drawable.bg_home_reasoning_chip
        )
        chip.setTextColor(
            ContextCompat.getColor(
                this,
                if (selected) R.color.home_primary else R.color.home_on_surface_variant
            )
        )
    }

    private fun startCustomRange() {
        customSelected = true
        updateChipSelection()
        val startBase = if (customStartMs > 0L) customStartMs
        else System.currentTimeMillis() - 24L * 3_600_000L
        showDateTimePicker(startBase, getString(R.string.usage_custom_start_title)) { pickedStart ->
            customStartMs = pickedStart
            val endBase = if (customEndMs > customStartMs) customEndMs
            else pickedStart + 24L * 3_600_000L
            showDateTimePicker(endBase, getString(R.string.usage_custom_end_title)) { pickedEnd ->
                customEndMs = pickedEnd
                if (customEndMs <= customStartMs) {
                    Toast.makeText(this, R.string.usage_invalid_range, Toast.LENGTH_SHORT).show()
                    customEndMs = customStartMs + 60_000L
                }
                loadStats()
            }
        }
    }

    private fun showDateTimePicker(
        initialMs: Long,
        title: String,
        onPicked: (Long) -> Unit,
    ) {
        val cal = Calendar.getInstance().apply { timeInMillis = initialMs }
        val dateDialog = DatePickerDialog(
            this,
            { _, year, month, dayOfMonth ->
                val chosen = Calendar.getInstance().apply {
                    timeInMillis = initialMs
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    set(Calendar.DAY_OF_MONTH, dayOfMonth)
                }
                TimePickerDialog(
                    this,
                    { _, hour, minute ->
                        chosen.set(Calendar.HOUR_OF_DAY, hour)
                        chosen.set(Calendar.MINUTE, minute)
                        chosen.set(Calendar.SECOND, 0)
                        chosen.set(Calendar.MILLISECOND, 0)
                        onPicked(chosen.timeInMillis)
                    },
                    cal.get(Calendar.HOUR_OF_DAY),
                    cal.get(Calendar.MINUTE),
                    true
                ).apply { setTitle(title) }.show()
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        )
        dateDialog.setTitle(title)
        dateDialog.show()
    }

    private fun currentRange(now: Long): Pair<Long, Long> {
        if (customSelected && customStartMs > 0L && customEndMs > customStartMs) {
            return customStartMs to customEndMs
        }
        val duration = presets.getOrNull(selectedPreset)?.durationMs
            ?: presets[3].durationMs
        return (now - duration) to now
    }

    // ── Data loading ────────────────────────────────────────────────────

    private fun loadStats() {
        loadJob?.cancel()
        val (startMs, endMs) = currentRange(System.currentTimeMillis())
        rangeLabel.text = getString(
            R.string.usage_range_label,
            formatDateTime(startMs),
            formatDateTime(endMs)
        )
        loadJob = scope.launch {
            val summary = withContext(Dispatchers.IO) {
                val records = AppDatabase.getInstance(this@UsageStatsActivity)
                    .llmUsageDao()
                    .getRecordsInRange(startMs, endMs)
                UsageStatsAggregator.aggregate(records, startMs, endMs)
            }
            if (isFinishing || isDestroyed) return@launch
            render(summary)
        }
    }

    private fun refreshBalance() {
        balanceJob?.cancel()
        val baseUrl = config.baseUrl
        val apiKey = config.apiKey
        val isDeepSeek = DeepSeekBalanceClient.isOfficialEndpoint(baseUrl)
        val isGlm = GlmQuotaClient.isOfficialEndpoint(baseUrl)
        if ((!isDeepSeek && !isGlm) || apiKey.isBlank()) {
            balanceView.visibility = View.GONE
            quotaCard.visibility = View.GONE
            return
        }
        balanceJob = scope.launch {
            if (isDeepSeek) {
                val balance = DeepSeekBalanceClient.fetch(apiKey, baseUrl)
                if (isFinishing || isDestroyed) return@launch
                quotaCard.visibility = View.GONE
                if (balance != null) {
                    balanceView.text = getString(R.string.account_balance_suffix, balance.display())
                    balanceView.visibility = View.VISIBLE
                } else {
                    balanceView.visibility = View.GONE
                }
            } else {
                val quota = GlmQuotaClient.fetch(apiKey, baseUrl)
                if (isFinishing || isDestroyed) return@launch
                if (quota != null) {
                    renderQuota(quota)
                } else {
                    quotaCard.visibility = View.GONE
                    balanceView.visibility = View.GONE
                }
            }
        }
    }

    private fun renderQuota(quota: GlmQuota) {
        val remaining = quota.remainingPercentage
        if (remaining != null) {
            balanceView.text = getString(R.string.glm_quota_suffix, remaining)
            balanceView.visibility = View.VISIBLE
        } else {
            balanceView.visibility = View.GONE
        }
        quotaCard.visibility = View.VISIBLE
        if (quota.level.isNotBlank()) {
            quotaLevelView.text = getString(R.string.glm_quota_level, quota.level)
            quotaLevelView.visibility = View.VISIBLE
        } else {
            quotaLevelView.visibility = View.GONE
        }
        bindQuotaWindow(quota5hView, quota.fiveHourLimit, R.string.glm_quota_5h)
        bindQuotaWindow(quotaWeeklyView, quota.weeklyLimit, R.string.glm_quota_weekly)
        bindQuotaWindow(quotaMonthlyView, quota.monthlyLimit, R.string.glm_quota_monthly)
    }

    private fun bindQuotaWindow(view: TextView, limit: GlmQuotaLimit?, stringRes: Int) {
        if (limit == null) {
            view.visibility = View.GONE
            return
        }
        val reset = if (limit.nextResetTime > 0L) formatDateTime(limit.nextResetTime) else "—"
        view.text = getString(stringRes, limit.remainingPercentage, reset)
        view.visibility = View.VISIBLE
    }

    // ── Rendering ───────────────────────────────────────────────────────

    private fun render(summary: UsageSummary) {
        val totals = summary.totals
        costView.text = formatCostMap(totals.costByCurrency)
        if (totals.hasUnpriced) {
            costNote.visibility = View.VISIBLE
            costNote.text = getString(R.string.usage_unpriced_note, totals.unpricedCalls)
        } else {
            costNote.visibility = View.GONE
        }
        totalTokensView.text = formatTokenValue(totals.totalTokens)
        inputTokensView.text = formatTokenValue(totals.promptTokens)
        cacheHitView.text = formatTokenValue(totals.cachedTokens)
        cacheMissView.text = formatTokenValue(totals.cacheMissTokens)
        outputTokensView.text = getString(
            R.string.usage_output_value,
            formatTokenValue(totals.completionTokens),
            formatTokenValue(totals.reasoningTokens)
        )
        callsView.text = totals.calls.toString()
        renderModels(summary.byModel)
    }

    private fun renderModels(models: List<ModelUsageSummary>) {
        modelsContainer.removeAllViews()
        if (models.isEmpty()) {
            modelsEmpty.visibility = View.VISIBLE
            return
        }
        modelsEmpty.visibility = View.GONE
        models.forEachIndexed { index, item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            val title = TextView(this).apply {
                text = item.model.ifBlank { "unknown" }
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(this@UsageStatsActivity, R.color.home_on_surface))
                includeFontPadding = false
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val meta = TextView(this).apply {
                text = getString(
                    R.string.usage_model_meta,
                    item.provider.ifBlank { "—" },
                    item.calls
                )
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@UsageStatsActivity, R.color.home_on_surface_variant))
                includeFontPadding = false
                setPadding(0, dp(3), 0, 0)
            }
            val costText = if (item.costByCurrency.isEmpty()) {
                getString(R.string.usage_model_cost_unpriced)
            } else {
                formatCostMap(item.costByCurrency)
            }
            val detail = TextView(this).apply {
                text = getString(
                    R.string.usage_model_detail,
                    formatTokenValue(item.promptTokens),
                    formatTokenValue(item.cachedTokens),
                    formatTokenValue(item.completionTokens),
                    costText
                )
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@UsageStatsActivity, R.color.home_on_surface_muted))
                includeFontPadding = false
                setPadding(0, dp(3), 0, 0)
            }
            row.addView(title)
            row.addView(meta)
            row.addView(detail)
            modelsContainer.addView(row)
            if (index < models.lastIndex) {
                modelsContainer.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(1)
                    )
                    setBackgroundColor(ContextCompat.getColor(this@UsageStatsActivity, R.color.home_outline))
                })
            }
        }
    }

    private fun formatCostMap(costs: Map<String, Double>): String {
        if (costs.isEmpty()) return getString(R.string.usage_cost_unpriced)
        return costs.entries.joinToString(" + ") { (currency, amount) ->
            formatCost(amount, currency)
        }
    }

    private fun formatCost(amount: Double, currency: String): String {
        val symbol = when (currency.uppercase()) {
            "CNY", "RMB" -> "¥"
            "USD" -> "$"
            else -> ""
        }
        val formatted = if (amount > 0.0 && amount < 0.01) {
            String.format(Locale.US, "%.4f", amount)
        } else {
            String.format(Locale.US, "%.2f", amount)
        }
        return if (symbol.isNotEmpty()) "$symbol$formatted" else "$formatted $currency"
    }

    private fun formatTokenValue(value: Long): String {
        val abs = kotlin.math.abs(value)
        return when {
            abs >= 1_000_000_000 -> String.format(Locale.US, "%.1fB", value / 1_000_000_000.0)
            abs >= 1_000_000 -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
            abs >= 1_000 -> String.format(Locale.US, "%.1fK", value / 1_000.0)
            else -> value.toString()
        }
    }

    private fun formatDateTime(timestamp: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        loadJob?.cancel()
        balanceJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
