package ai.sillygirl.notification

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class NotificationLogStatus(val labelZh: String, val labelEn: String) {
    FORWARDED("已转发", "Forwarded"),
    AGENT_TRIGGERED("已触发AI", "Agent triggered"),
    IGNORED("已忽略", "Ignored"),
    SKIPPED("已跳过", "Skipped"),
    FAILED("失败", "Failed"),
}

data class NotificationLogEntry(
    val timestamp: Long,
    val appName: String,
    val packageName: String,
    val title: String,
    val status: NotificationLogStatus,
    val detail: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("ts", timestamp)
        .put("app", appName)
        .put("pkg", packageName)
        .put("title", title)
        .put("status", status.name)
        .put("detail", detail)

    companion object {
        fun fromJson(obj: JSONObject): NotificationLogEntry? {
            val statusName = obj.optString("status")
            val status = NotificationLogStatus.entries.firstOrNull { it.name == statusName }
                ?: return null
            return NotificationLogEntry(
                timestamp = obj.optLong("ts", 0L),
                appName = obj.optString("app"),
                packageName = obj.optString("pkg"),
                title = obj.optString("title"),
                status = status,
                detail = obj.optString("detail"),
            )
        }
    }
}

/**
 * Persists recent notification triage & forwarding logs so users can inspect
 * what notifications were received, filtered, skipped, or forwarded.
 */
object NotificationLogStore {

    private const val FILE_NAME = "notification_forward_logs.json"
    private const val MAX_ENTRIES = 100
    private val lock = Any()

    private fun logFile(context: Context): File = File(context.filesDir, FILE_NAME)

    fun append(
        context: Context,
        event: NotificationEvent,
        status: NotificationLogStatus,
        detail: String,
    ) {
        val entry = NotificationLogEntry(
            timestamp = System.currentTimeMillis(),
            appName = event.appName.ifBlank { event.packageName },
            packageName = event.packageName,
            title = event.title.ifBlank { event.text.take(60) }.take(80),
            status = status,
            detail = detail.take(240),
        )
        appendEntry(context, entry)
    }

    fun appendEntry(context: Context, entry: NotificationLogEntry) {
        synchronized(lock) {
            val entries = readAllLocked(context).toMutableList()
            entries.add(0, entry)
            if (entries.size > MAX_ENTRIES) {
                entries.subList(MAX_ENTRIES, entries.size).clear()
            }
            writeAllLocked(context, entries)
        }
    }

    fun readAll(context: Context): List<NotificationLogEntry> {
        synchronized(lock) {
            return readAllLocked(context)
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            runCatching { logFile(context).delete() }
        }
    }

    fun formatForDisplay(entries: List<NotificationLogEntry>, isChinese: Boolean): String {
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        return entries.joinToString("\n\n") { entry ->
            val time = fmt.format(Date(entry.timestamp))
            val statusLabel = if (isChinese) entry.status.labelZh else entry.status.labelEn
            val header = "[$time] [$statusLabel] ${entry.appName}"
            buildString {
                append(header)
                if (entry.title.isNotBlank()) {
                    append("\n${entry.title}")
                }
                if (entry.detail.isNotBlank()) {
                    append("\n${entry.detail}")
                }
            }
        }
    }

    private fun readAllLocked(context: Context): List<NotificationLogEntry> {
        val file = logFile(context)
        if (!file.exists()) return emptyList()
        return try {
            val raw = file.readText()
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    NotificationLogEntry.fromJson(obj)?.let(::add)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeAllLocked(context: Context, entries: List<NotificationLogEntry>) {
        try {
            val arr = JSONArray()
            for (entry in entries) {
                arr.put(entry.toJson())
            }
            logFile(context).writeText(arr.toString())
        } catch (_: Exception) {
        }
    }
}
