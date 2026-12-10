package ai.sillygirl.ui

import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.App
import ai.sillygirl.R
import ai.sillygirl.browser.BrowserHistoryStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BrowserHistoryActivity : BaseActivity() {

    companion object {
        const val EXTRA_URL = "selected_url"
    }

    private lateinit var historyStore: BrowserHistoryStore
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: View
    private lateinit var clearBtn: View
    private val items = mutableListOf<HistoryRow>()
    private lateinit var adapter: HistoryAdapter

    private sealed class HistoryRow {
        data class Header(val title: String) : HistoryRow()
        data class EntryRow(val entry: BrowserHistoryStore.Entry) : HistoryRow()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser_history)

        historyStore = App.agentService?.getBrowserManager()?.historyStore
            ?: BrowserHistoryStore(this)

        recyclerView = findViewById(R.id.rv_history)
        emptyView = findViewById(R.id.layout_history_empty)
        clearBtn = findViewById(R.id.btn_history_clear)

        findViewById<View>(R.id.btn_history_done).setOnClickListener { finish() }
        clearBtn.setOnClickListener { confirmClear() }

        adapter = HistoryAdapter(items) { entry ->
            setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, entry.url))
            finish()
        }
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        reloadList()
    }

    private fun reloadList() {
        items.clear()
        val groups = historyStore.groupedByDay()
        for (group in groups) {
            items.add(HistoryRow.Header(formatDayLabel(group.dayStartMs)))
            for (entry in group.entries) {
                items.add(HistoryRow.EntryRow(entry))
            }
        }
        adapter.notifyDataSetChanged()
        val isEmpty = items.isEmpty()
        emptyView.visibility = if (isEmpty) View.VISIBLE else View.GONE
        recyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE
        clearBtn.visibility = if (isEmpty) View.INVISIBLE else View.VISIBLE
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle(R.string.browser_history_clear_confirm_title)
            .setMessage(R.string.browser_history_clear_confirm_msg)
            .setPositiveButton(R.string.browser_history_clear_confirm_btn) { _, _ ->
                historyStore.clearAll()
                reloadList()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun formatDayLabel(dayStartMs: Long): String {
        if (DateUtils.isToday(dayStartMs)) return getString(R.string.browser_history_today)
        if (DateUtils.isToday(dayStartMs + DateUtils.DAY_IN_MILLIS)) {
            return getString(R.string.browser_history_yesterday)
        }
        return SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date(dayStartMs))
    }

    private class HistoryAdapter(
        private val rows: List<HistoryRow>,
        private val onClick: (BrowserHistoryStore.Entry) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is HistoryRow.Header -> 0
            is HistoryRow.EntryRow -> 1
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) {
                HeaderVH(inflater.inflate(R.layout.item_browser_history_header, parent, false))
            } else {
                EntryVH(inflater.inflate(R.layout.item_browser_history, parent, false))
            }
        }

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is HistoryRow.Header -> (holder as HeaderVH).title.text = row.title
                is HistoryRow.EntryRow -> {
                    val vh = holder as EntryVH
                    val entry = row.entry
                    vh.title.text = entry.title.ifBlank { entry.domain }
                    vh.url.text = entry.url
                    vh.time.text = timeFormat.format(Date(entry.timestampMs))
                    vh.itemView.setOnClickListener { onClick(entry) }
                }
            }
        }

        private class HeaderVH(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.tv_day_header)
        }

        private class EntryVH(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.tv_history_title)
            val url: TextView = view.findViewById(R.id.tv_history_url)
            val time: TextView = view.findViewById(R.id.tv_history_time)
        }
    }
}
