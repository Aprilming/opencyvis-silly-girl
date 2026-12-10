package ai.sillygirl.storage

import android.content.Context
import java.io.File

/** A step screenshot that has been persisted for the in-app transcript. */
data class SavedStepScreenshot(
    val conversationId: Long,
    val step: Int,
    val path: String,
)

/**
 * Stores chat step screenshots in app-private storage.
 *
 * Only file paths are recorded in Room. The frames are **never** put into the
 * LLM message list, so keeping them for the transcript cannot grow the model
 * context — it only costs disk, which the Storage settings can reclaim.
 */
object ConversationMediaStore {
    private const val ROOT_DIR = "chat_media"

    data class Usage(val count: Int, val bytes: Long)

    fun rootDir(context: Context): File = File(context.filesDir, ROOT_DIR)

    fun conversationDir(context: Context, conversationId: Long): File =
        File(rootDir(context), conversationId.toString())

    /** Writes an already-encoded JPEG; returns the absolute path or null. */
    fun saveStepScreenshot(
        context: Context,
        conversationId: Long,
        step: Int,
        bytes: ByteArray,
    ): String? {
        if (bytes.isEmpty()) return null
        return runCatching {
            val dir = conversationDir(context, conversationId)
            if (!dir.isDirectory && !dir.mkdirs()) return null
            val file = File(dir, "step_${step}_${System.currentTimeMillis()}.jpg")
            file.writeBytes(bytes)
            file.absolutePath
        }.getOrNull()
    }

    fun deleteConversation(context: Context, conversationId: Long) {
        runCatching { conversationDir(context, conversationId).deleteRecursively() }
    }

    fun usage(context: Context): Usage {
        val root = rootDir(context)
        if (!root.isDirectory) return Usage(0, 0)
        var count = 0
        var bytes = 0L
        root.walkTopDown().forEach { file ->
            if (file.isFile) {
                count++
                bytes += file.length()
            }
        }
        return Usage(count, bytes)
    }

    fun clearAll(context: Context): Usage {
        val before = usage(context)
        runCatching { rootDir(context).deleteRecursively() }
        return before
    }
}
