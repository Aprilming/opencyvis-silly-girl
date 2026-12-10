package ai.sillygirl.engine

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * In-memory ring buffer of recent runtime diagnostic logs (step timing,
 * input injection, capture fallbacks) so users can inspect them directly
 * inside the app without connecting adb logcat.
 */
object DebugLogBuffer {

    private const val MAX_ENTRIES = 500
    private val lock = Any()
    private val entries = ArrayDeque<Entry>(MAX_ENTRIES)

    data class Entry(
        val timestampMs: Long,
        val level: String,
        val tag: String,
        val message: String,
    )

    fun i(tag: String, message: String) = record("I", tag, message)

    fun w(tag: String, message: String) = record("W", tag, message)

    fun e(tag: String, message: String) = record("E", tag, message)

    fun record(
        level: String,
        tag: String,
        message: String,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(Entry(timestampMs, level, tag, message))
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun snapshot(limit: Int = MAX_ENTRIES): List<Entry> = synchronized(lock) {
        if (entries.isEmpty()) return emptyList()
        val list = entries.toList()
        if (limit <= 0 || list.size <= limit) list else list.takeLast(limit)
    }

    fun formatText(limit: Int = MAX_ENTRIES): String {
        val list = snapshot(limit)
        if (list.isEmpty()) return ""
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        return buildString {
            for (entry in list) {
                append(fmt.format(Date(entry.timestampMs)))
                append(' ')
                append(entry.level)
                append('/')
                append(entry.tag)
                append(": ")
                append(entry.message)
                append('\n')
            }
        }.trimEnd()
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }
}
