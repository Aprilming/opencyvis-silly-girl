package ai.sillygirl.browser

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Persistent bookmark store for the built-in browser.
 */
class BrowserBookmarkStore(context: Context) {

    data class Bookmark(
        val id: String,
        val url: String,
        val title: String,
        val createdAtMs: Long
    ) {
        val domain: String
            get() = runCatching { Uri.parse(url).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: url
    }

    private val storeFile = File(context.applicationContext.filesDir, FILE_NAME)
    private val lock = Any()
    private val bookmarks = mutableListOf<Bookmark>()

    init {
        load()
    }

    fun add(url: String, title: String, nowMs: Long = System.currentTimeMillis()): Bookmark? {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isEmpty() || trimmedUrl == "about:blank") return null
        val cleanTitle = title.trim()

        synchronized(lock) {
            val existingIndex = bookmarks.indexOfFirst { it.url == trimmedUrl }
            if (existingIndex >= 0) {
                val existing = bookmarks[existingIndex]
                val updated = existing.copy(
                    title = cleanTitle.ifEmpty { existing.title }
                )
                bookmarks[existingIndex] = updated
                saveLocked()
                return updated
            }
            val item = Bookmark(
                id = UUID.randomUUID().toString(),
                url = trimmedUrl,
                title = cleanTitle,
                createdAtMs = nowMs
            )
            bookmarks.add(0, item)
            saveLocked()
            return item
        }
    }

    fun removeByUrl(url: String): Boolean {
        val trimmed = url.trim()
        synchronized(lock) {
            val removed = bookmarks.removeAll { it.url == trimmed }
            if (removed) saveLocked()
            return removed
        }
    }

    fun removeById(id: String): Boolean {
        synchronized(lock) {
            val removed = bookmarks.removeAll { it.id == id }
            if (removed) saveLocked()
            return removed
        }
    }

    fun isBookmarked(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "about:blank") return false
        synchronized(lock) {
            return bookmarks.any { it.url == trimmed }
        }
    }

    fun all(): List<Bookmark> = synchronized(lock) { bookmarks.toList() }

    fun clearAll() {
        synchronized(lock) {
            bookmarks.clear()
            saveLocked()
        }
    }

    private fun load() {
        if (!storeFile.exists()) return
        synchronized(lock) {
            runCatching {
                val arr = JSONArray(storeFile.readText())
                bookmarks.clear()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim()
                    if (url.isEmpty()) continue
                    bookmarks.add(
                        Bookmark(
                            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                            url = url,
                            title = obj.optString("title"),
                            createdAtMs = obj.optLong("createdAtMs", 0L)
                        )
                    )
                }
            }.onFailure {
                Log.w(TAG, "Failed to load bookmarks: ${it.message}")
            }
        }
    }

    private fun saveLocked() {
        runCatching {
            val arr = JSONArray()
            for (b in bookmarks) {
                arr.put(
                    JSONObject().apply {
                        put("id", b.id)
                        put("url", b.url)
                        put("title", b.title)
                        put("createdAtMs", b.createdAtMs)
                    }
                )
            }
            storeFile.writeText(arr.toString())
        }.onFailure {
            Log.w(TAG, "Failed to save bookmarks: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "BrowserBookmarkStore"
        private const val FILE_NAME = "browser_bookmarks.json"
    }
}
