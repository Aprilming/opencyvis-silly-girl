package ai.sillygirl.browser

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.UUID

/**
 * Persistent 7-day browsing history store for the built-in browser.
 */
class BrowserHistoryStore(context: Context) {

    data class Entry(
        val id: String,
        val url: String,
        val title: String,
        val timestampMs: Long
    ) {
        val domain: String
            get() = runCatching { Uri.parse(url).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: url
    }

    data class DayGroup(
        val dayStartMs: Long,
        val entries: List<Entry>
    )

    private val storeFile = File(context.applicationContext.filesDir, FILE_NAME)
    private val lock = Any()
    private val entries = mutableListOf<Entry>()

    init {
        load()
    }

    fun record(url: String, title: String, nowMs: Long = System.currentTimeMillis()) {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isEmpty() || trimmedUrl == "about:blank") return
        val scheme = runCatching { Uri.parse(trimmedUrl).scheme?.lowercase() }.getOrNull()
        if (scheme != "http" && scheme != "https") return

        val cleanTitle = title.trim()
        synchronized(lock) {
            val latest = entries.firstOrNull()
            if (latest != null && latest.url == trimmedUrl) {
                if (cleanTitle.isNotEmpty() && latest.title != cleanTitle) {
                    entries[0] = latest.copy(title = cleanTitle)
                    saveLocked()
                }
                return
            }
            entries.add(
                0,
                Entry(
                    id = UUID.randomUUID().toString(),
                    url = trimmedUrl,
                    title = cleanTitle,
                    timestampMs = nowMs
                )
            )
            pruneLocked(nowMs)
            saveLocked()
        }
    }

    fun allEntries(nowMs: Long = System.currentTimeMillis()): List<Entry> = synchronized(lock) {
        pruneLocked(nowMs)
        entries.toList()
    }

    fun groupedByDay(nowMs: Long = System.currentTimeMillis()): List<DayGroup> {
        val recent = allEntries(nowMs)
        if (recent.isEmpty()) return emptyList()
        val cal = Calendar.getInstance()
        val grouped = linkedMapOf<Long, MutableList<Entry>>()
        for (entry in recent) {
            cal.timeInMillis = entry.timestampMs
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            val dayStart = cal.timeInMillis
            grouped.getOrPut(dayStart) { mutableListOf() }.add(entry)
        }
        return grouped.entries
            .sortedByDescending { it.key }
            .map { (dayStart, list) ->
                DayGroup(dayStart, list.sortedByDescending { it.timestampMs })
            }
    }

    fun knownDomains(): Set<String> = synchronized(lock) {
        entries.mapNotNull { entry ->
            runCatching { Uri.parse(entry.url).host?.lowercase()?.takeIf { it.isNotBlank() } }
                .getOrNull()
        }.toSet()
    }

    fun clearAll() {
        synchronized(lock) {
            entries.clear()
            saveLocked()
        }
    }

    private fun pruneLocked(nowMs: Long) {
        val cutoff = nowMs - RETENTION_MS
        entries.removeAll { it.timestampMs < cutoff }
        if (entries.size > MAX_ENTRIES) {
            entries.subList(MAX_ENTRIES, entries.size).clear()
        }
    }

    private fun load() {
        if (!storeFile.exists()) return
        synchronized(lock) {
            runCatching {
                val raw = storeFile.readText()
                val arr = JSONArray(raw)
                entries.clear()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim()
                    if (url.isEmpty()) continue
                    entries.add(
                        Entry(
                            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                            url = url,
                            title = obj.optString("title"),
                            timestampMs = obj.optLong("timestampMs", 0L)
                        )
                    )
                }
                val before = entries.size
                pruneLocked(System.currentTimeMillis())
                if (entries.size != before) saveLocked()
            }.onFailure {
                Log.w(TAG, "Failed to load browser history: ${it.message}")
            }
        }
    }

    private fun saveLocked() {
        runCatching {
            val arr = JSONArray()
            for (entry in entries) {
                arr.put(
                    JSONObject().apply {
                        put("id", entry.id)
                        put("url", entry.url)
                        put("title", entry.title)
                        put("timestampMs", entry.timestampMs)
                    }
                )
            }
            storeFile.writeText(arr.toString())
        }.onFailure {
            Log.w(TAG, "Failed to save browser history: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "BrowserHistoryStore"
        private const val FILE_NAME = "browser_history.json"
        private const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        private const val MAX_ENTRIES = 1000
    }
}
