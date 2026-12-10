package ai.sillygirl.ui

import android.content.Intent
import android.os.Bundle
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
import ai.sillygirl.browser.BrowserBookmarkStore

class BrowserBookmarksActivity : BaseActivity() {

    companion object {
        const val EXTRA_URL = "selected_url"
    }

    private lateinit var bookmarkStore: BrowserBookmarkStore
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: View
    private val items = mutableListOf<BrowserBookmarkStore.Bookmark>()
    private lateinit var adapter: BookmarkAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser_bookmarks)

        bookmarkStore = App.agentService?.getBrowserManager()?.bookmarkStore
            ?: BrowserBookmarkStore(this)

        recyclerView = findViewById(R.id.rv_bookmarks)
        emptyView = findViewById(R.id.layout_bookmarks_empty)
        findViewById<View>(R.id.btn_bookmarks_done).setOnClickListener { finish() }

        adapter = BookmarkAdapter(
            items = items,
            onOpen = { bookmark ->
                setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, bookmark.url))
                finish()
            },
            onDelete = { bookmark ->
                bookmarkStore.removeById(bookmark.id)
                reloadList()
            }
        )
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter
        reloadList()
    }

    private fun reloadList() {
        items.clear()
        items.addAll(bookmarkStore.all())
        adapter.notifyDataSetChanged()
        val isEmpty = items.isEmpty()
        emptyView.visibility = if (isEmpty) View.VISIBLE else View.GONE
        recyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private class BookmarkAdapter(
        private val items: List<BrowserBookmarkStore.Bookmark>,
        private val onOpen: (BrowserBookmarkStore.Bookmark) -> Unit,
        private val onDelete: (BrowserBookmarkStore.Bookmark) -> Unit
    ) : RecyclerView.Adapter<BookmarkAdapter.VH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_browser_bookmark, parent, false)
            return VH(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.title.ifBlank { item.domain }
            holder.url.text = item.url
            holder.itemView.setOnClickListener { onOpen(item) }
            holder.deleteBtn.setOnClickListener { onDelete(item) }
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.tv_bookmark_title)
            val url: TextView = view.findViewById(R.id.tv_bookmark_url)
            val deleteBtn: ImageButton = view.findViewById(R.id.btn_bookmark_delete)
        }
    }
}
