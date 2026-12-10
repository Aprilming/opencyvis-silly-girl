package ai.sillygirl.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.URLUtil
import ai.sillygirl.sandbox.RootfsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Downloads files from the built-in browser into the Linux VM's user home
 * directory (`/root/Downloads`), persisting download records for both the UI
 * and `browser_use` AI actions.
 */
class BrowserDownloadStore(context: Context) {

    enum class Status(val key: String) {
        DOWNLOADING("downloading"),
        COMPLETED("completed"),
        FAILED("failed");

        companion object {
            fun fromKey(raw: String?): Status =
                entries.firstOrNull { it.key == raw } ?: FAILED
        }
    }

    data class Record(
        val id: String,
        val fileName: String,
        val url: String,
        val hostPath: String,
        val vmPath: String,
        val sizeBytes: Long,
        val status: Status,
        val error: String? = null,
        val timestampMs: Long = System.currentTimeMillis()
    )

    fun interface Listener {
        fun onDownloadsChanged(records: List<Record>)
    }

    private val appContext = context.applicationContext
    private val storeFile = File(appContext.filesDir, FILE_NAME)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val records = mutableListOf<Record>()
    @Volatile private var listener: Listener? = null

    private val httpClient: OkHttpClient by lazy {
        ai.sillygirl.network.HttpClientProvider.newBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    init {
        load()
    }

    fun setListener(listener: Listener?) {
        this.listener = listener
        if (listener != null) {
            mainHandler.post { listener.onDownloadsChanged(all()) }
        }
    }

    fun vmDownloadsDir(): File {
        val rootfsDir = RootfsManager.getInstance(appContext).rootfsDir
        return File(rootfsDir, "root/Downloads").apply { mkdirs() }
    }

    fun all(): List<Record> = synchronized(lock) { records.toList() }

    fun enqueueDownload(
        url: String,
        userAgent: String? = null,
        contentDisposition: String? = null,
        mimeType: String? = null,
        onFinished: ((Record) -> Unit)? = null
    ) {
        scope.launch {
            val result = downloadBlocking(url, userAgent, contentDisposition, mimeType)
            if (onFinished != null) {
                mainHandler.post { onFinished(result) }
            }
        }
    }

    suspend fun downloadBlocking(
        url: String,
        userAgent: String? = null,
        contentDisposition: String? = null,
        mimeType: String? = null
    ): Record = withContext(Dispatchers.IO) {
        val dir = vmDownloadsDir()
        val guessed = sanitizeFileName(
            URLUtil.guessFileName(url, contentDisposition, mimeType)
        )
        val targetFile = uniqueFile(dir, guessed)
        val vmPath = "$VM_DOWNLOADS_PREFIX/${targetFile.name}"
        val id = UUID.randomUUID().toString()

        val initial = Record(
            id = id,
            fileName = targetFile.name,
            url = url,
            hostPath = targetFile.absolutePath,
            vmPath = vmPath,
            sizeBytes = 0L,
            status = Status.DOWNLOADING
        )
        upsertRecord(initial)

        val finalRecord = try {
            val reqBuilder = Request.Builder().url(url)
            if (!userAgent.isNullOrBlank()) {
                reqBuilder.header("User-Agent", userAgent)
            }
            val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            if (!cookies.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookies)
            }

            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} ${resp.message}")
                }
                val body = resp.body ?: throw IllegalStateException("Empty response body")
                var totalBytes = 0L
                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            totalBytes += read
                        }
                    }
                }
                initial.copy(
                    sizeBytes = totalBytes,
                    status = Status.COMPLETED
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Download failed for $url: ${e.message}")
            runCatching { targetFile.delete() }
            initial.copy(
                status = Status.FAILED,
                error = e.message ?: "Download failed"
            )
        }

        upsertRecord(finalRecord)
        finalRecord
    }

    fun deleteRecord(id: String, deleteFile: Boolean = true) {
        synchronized(lock) {
            val idx = records.indexOfFirst { it.id == id }
            if (idx < 0) return
            val removed = records.removeAt(idx)
            if (deleteFile) {
                runCatching { File(removed.hostPath).delete() }
            }
            saveLocked()
        }
        notifyListener()
    }

    fun clearAll(deleteFiles: Boolean = false) {
        synchronized(lock) {
            if (deleteFiles) {
                for (r in records) {
                    runCatching { File(r.hostPath).delete() }
                }
            }
            records.clear()
            saveLocked()
        }
        notifyListener()
    }

    private fun upsertRecord(record: Record) {
        synchronized(lock) {
            val idx = records.indexOfFirst { it.id == record.id }
            if (idx >= 0) {
                records[idx] = record
            } else {
                records.add(0, record)
                if (records.size > MAX_RECORDS) {
                    records.subList(MAX_RECORDS, records.size).clear()
                }
            }
            saveLocked()
        }
        notifyListener()
    }

    private fun notifyListener() {
        val currentListener = listener ?: return
        val snapshot = all()
        mainHandler.post { currentListener.onDownloadsChanged(snapshot) }
    }

    private fun uniqueFile(dir: File, baseName: String): File {
        var candidate = File(dir, baseName)
        if (!candidate.exists()) return candidate
        val dot = baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""
        var counter = 1
        while (candidate.exists() && counter < 1000) {
            candidate = File(dir, "$stem ($counter)$ext")
            counter++
        }
        return candidate
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim()
        return cleaned.ifBlank { "download_${System.currentTimeMillis()}" }
    }

    private fun load() {
        if (!storeFile.exists()) return
        synchronized(lock) {
            runCatching {
                val arr = JSONArray(storeFile.readText())
                records.clear()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id")
                    if (id.isBlank()) continue
                    val status = Status.fromKey(obj.optString("status"))
                    records.add(
                        Record(
                            id = id,
                            fileName = obj.optString("fileName"),
                            url = obj.optString("url"),
                            hostPath = obj.optString("hostPath"),
                            vmPath = obj.optString("vmPath"),
                            sizeBytes = obj.optLong("sizeBytes", 0L),
                            status = if (status == Status.DOWNLOADING) Status.FAILED else status,
                            error = obj.optString("error").takeIf { it.isNotBlank() },
                            timestampMs = obj.optLong("timestampMs", 0L)
                        )
                    )
                }
            }.onFailure {
                Log.w(TAG, "Failed to load downloads: ${it.message}")
            }
        }
    }

    private fun saveLocked() {
        runCatching {
            val arr = JSONArray()
            for (r in records) {
                arr.put(
                    JSONObject().apply {
                        put("id", r.id)
                        put("fileName", r.fileName)
                        put("url", r.url)
                        put("hostPath", r.hostPath)
                        put("vmPath", r.vmPath)
                        put("sizeBytes", r.sizeBytes)
                        put("status", r.status.key)
                        if (r.error != null) put("error", r.error)
                        put("timestampMs", r.timestampMs)
                    }
                )
            }
            storeFile.writeText(arr.toString())
        }.onFailure {
            Log.w(TAG, "Failed to save downloads: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "BrowserDownloadStore"
        private const val FILE_NAME = "browser_downloads.json"
        private const val VM_DOWNLOADS_PREFIX = "/root/Downloads"
        private const val MAX_RECORDS = 200
    }
}
