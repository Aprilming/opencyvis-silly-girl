package ai.sillygirl.ui

import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import ai.sillygirl.BaseActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.App
import ai.sillygirl.R
import ai.sillygirl.browser.BrowserDownloadStore

class BrowserDownloadsActivity : BaseActivity() {

    private lateinit var downloadStore: BrowserDownloadStore
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: View
    private lateinit var clearBtn: View
    private val items = mutableListOf<BrowserDownloadStore.Record>()
    private lateinit var adapter: DownloadAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser_downloads)

        downloadStore = App.agentService?.getBrowserManager()?.downloadStore
            ?: BrowserDownloadStore(this)

        recyclerView = findViewById(R.id.rv_downloads)
        emptyView = findViewById(R.id.layout_downloads_empty)
        clearBtn = findViewById(R.id.btn_downloads_clear)

        findViewById<View>(R.id.btn_downloads_done).setOnClickListener { finish() }
        clearBtn.setOnClickListener {
            downloadStore.clearAll(deleteFiles = false)
        }

        adapter = DownloadAdapter(items) { record ->
            downloadStore.deleteRecord(record.id, deleteFile = true)
        }
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        downloadStore.setListener { records ->
            items.clear()
            items.addAll(records)
            adapter.notifyDataSetChanged()
            val isEmpty = items.isEmpty()
            emptyView.visibility = if (isEmpty) View.VISIBLE else View.GONE
            recyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE
            clearBtn.visibility = if (isEmpty) View.INVISIBLE else View.VISIBLE
        }
    }

    override fun onDestroy() {
        downloadStore.setListener(null)
        super.onDestroy()
    }

    private class DownloadAdapter(
        private val items: List<BrowserDownloadStore.Record>,
        private val onDelete: (BrowserDownloadStore.Record) -> Unit
    ) : RecyclerView.Adapter<DownloadAdapter.VH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_browser_download, parent, false)
            return VH(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val ctx = holder.itemView.context
            holder.name.text = item.fileName
            holder.vmPath.text = item.vmPath
            holder.meta.text = when (item.status) {
                BrowserDownloadStore.Status.DOWNLOADING ->
                    ctx.getString(R.string.browser_download_status_downloading)
                BrowserDownloadStore.Status.FAILED ->
                    "${ctx.getString(R.string.browser_download_status_failed)}: ${item.error.orEmpty()}"
                BrowserDownloadStore.Status.COMPLETED ->
                    Formatter.formatShortFileSize(ctx, item.sizeBytes)
            }
            holder.deleteBtn.setOnClickListener { onDelete(item) }
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.tv_download_name)
            val vmPath: TextView = view.findViewById(R.id.tv_download_vm_path)
            val meta: TextView = view.findViewById(R.id.tv_download_meta)
            val deleteBtn: ImageButton = view.findViewById(R.id.btn_download_delete)
        }
    }
}
