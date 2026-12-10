package ai.sillygirl.sandbox

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * User-picked external folders that are bind-mounted into every sandbox shell
 * at `/var/sillygirl/mounts/<name>`.
 *
 * The system folder picker hands us a SAF tree URI, but PRoot can only bind an
 * ordinary host path. Only `com.android.externalstorage.documents` trees map
 * back to one (internal storage or an SD card); cloud providers such as Drive
 * do not and are rejected at pick time.
 *
 * Entries are persisted in SharedPreferences so they survive process death and
 * reboots. The persisted URI grant is released when an entry is removed.
 */
class ExternalMountStore(private val context: Context) {

    data class Entry(
        val id: String,
        val name: String,
        val treeUri: String,
        val hostPath: String,
        val displayName: String,
        val writable: Boolean,
    ) {
        val linuxPath: String get() = "$MOUNT_ROOT$name"
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun entries(): List<Entry> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val name = obj.optString("name")
                    val hostPath = obj.optString("hostPath")
                    if (name.isBlank() || hostPath.isBlank()) continue
                    add(
                        Entry(
                            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                            name = name,
                            treeUri = obj.optString("treeUri"),
                            hostPath = hostPath,
                            displayName = obj.optString("displayName").ifBlank { name },
                            writable = obj.optBoolean("writable", true),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    /** Bind specs for [SessionMounts.build]. Invalid entries are skipped. */
    fun toSessionMounts(): List<Pair<String, String>> =
        entries().mapNotNull { entry ->
            val dir = File(entry.hostPath)
            if (dir.isDirectory) entry.linuxPath to entry.hostPath else null
        }

    /**
     * Persist a picked tree. Returns null when the URI cannot be mapped to a
     * real directory, the name is invalid/duplicate, or the cap is reached.
     */
    suspend fun add(treeUri: Uri, requestedName: String): AddResult = withContext(Dispatchers.IO) {
        val name = sanitizeName(requestedName)
            ?: return@withContext AddResult.InvalidName
        val current = entries()
        if (current.size >= MAX_MOUNTS) return@withContext AddResult.LimitReached
        if (current.any { it.name.equals(name, ignoreCase = true) }) {
            return@withContext AddResult.DuplicateName
        }

        val hostPath = resolveHostPath(treeUri)
            ?: return@withContext AddResult.NotResolvable
        // Hold the grant across reboots as well as this process. Best effort:
        // some providers only grant it for the lifetime of the picker result.
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val displayName = runCatching {
            DocumentsContract.getTreeDocumentId(treeUri).substringAfter(':', name)
        }.getOrDefault(name).ifBlank { name }

        val writable = probeWritable(hostPath)
        val entry = Entry(
            id = UUID.randomUUID().toString(),
            name = name,
            treeUri = treeUri.toString(),
            hostPath = hostPath,
            displayName = displayName,
            writable = writable,
        )
        save(current + entry)
        ensureMountPoint(context, name)
        Log.i(TAG, "mounted ${entry.linuxPath} -> $hostPath (writable=$writable)")
        AddResult.Added(entry)
    }

    fun rename(id: String, requestedName: String): Boolean {
        val name = sanitizeName(requestedName) ?: return false
        val current = entries()
        if (current.any { it.id != id && it.name.equals(name, ignoreCase = true) }) return false
        val target = current.firstOrNull { it.id == id } ?: return false
        val oldMountPoint = File(rootfsDir(context), "var/sillygirl/mounts/${target.name}")
        val updated = current.map { if (it.id == id) it.copy(name = name) else it }
        save(updated)
        // Recreate the guest-side target for the new name so the next shell
        // can bind it even on a rootfs installed by an older build.
        ensureMountPoint(context, name)
        runCatching { if (oldMountPoint.listFiles().isNullOrEmpty()) oldMountPoint.delete() }
        return true
    }

    fun remove(id: String): Boolean {
        val current = entries()
        val target = current.firstOrNull { it.id == id } ?: return false
        val remaining = current.filterNot { it.id == id }
        save(remaining)
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(target.treeUri),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        runCatching {
            File(rootfsDir(context), "var/sillygirl/mounts/${target.name}").delete()
        }
        return true
    }

    /** Re-probe writability, e.g. after returning from the system picker/settings. */
    fun refreshWritability(): List<Entry> {
        val current = entries()
        val refreshed = current.map { entry ->
            val writable = probeWritable(entry.hostPath)
            if (writable != entry.writable) entry.copy(writable = writable) else entry
        }
        if (refreshed != current) save(refreshed)
        return refreshed
    }

    private fun save(list: List<Entry>) {
        val array = JSONArray()
        for (entry in list) {
            array.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("name", entry.name)
                    put("treeUri", entry.treeUri)
                    put("hostPath", entry.hostPath)
                    put("displayName", entry.displayName)
                    put("writable", entry.writable)
                },
            )
        }
        prefs.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }

    /**
     * Decode a SAF tree URI into a POSIX path. Only externalstorage documents
     * have one; everything else returns null.
     */
    fun resolveHostPath(treeUri: Uri): String? {
        if (treeUri.authority != EXTERNALSTORAGE_AUTHORITY) return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return null
        val sep = docId.indexOf(':')
        val volume = if (sep < 0) docId else docId.substring(0, sep)
        val relative = if (sep < 0) "" else docId.substring(sep + 1)
        val volumeRoot = resolveVolumeRoot(volume) ?: return null
        val full = if (relative.isEmpty()) volumeRoot else File(volumeRoot, relative)
        if (!full.isDirectory) return null
        return full.absolutePath
    }

    private fun resolveVolumeRoot(volume: String): File? {
        if (volume.equals("primary", ignoreCase = true)) {
            return Environment.getExternalStorageDirectory()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            sm?.storageVolumes
                ?.firstOrNull { it.uuid?.equals(volume, ignoreCase = true) == true }
                ?.directory
                ?.let { return it }
        }
        return File("/storage/$volume").takeIf { it.isDirectory }
    }

    /** Create + delete a probe file so the badge reflects what PRoot will see. */
    fun probeWritable(hostPath: String): Boolean {
        val dir = File(hostPath)
        if (!dir.isDirectory) return false
        val probe = File(dir, ".sillygirl-probe-${UUID.randomUUID()}")
        return runCatching {
            probe.outputStream().use { it.write(0) }
            true
        }.getOrDefault(false).also { runCatching { probe.delete() } }
    }

    sealed interface AddResult {
        data class Added(val entry: Entry) : AddResult
        data object InvalidName : AddResult
        data object DuplicateName : AddResult
        data object LimitReached : AddResult
        data object NotResolvable : AddResult
    }

    companion object {
        const val MAX_MOUNTS = 10
        const val MOUNT_ROOT = "/var/sillygirl/mounts/"
        private const val PREFS_NAME = "sillygirl_external_mounts"
        private const val KEY_ENTRIES = "entries"
        private const val EXTERNALSTORAGE_AUTHORITY = "com.android.externalstorage.documents"
        private const val TAG = "ExternalMounts"

        private fun rootfsDir(context: Context): File =
            File(context.filesDir, "alpine-rootfs")

        /** Create the guest-side bind target; PRoot skips missing targets. */
        fun ensureMountPoint(context: Context, name: String) {
            File(rootfsDir(context), "var/sillygirl/mounts/$name").mkdirs()
        }

        /**
         * A mount name becomes a directory name inside the guest, so keep it
         * to letters/digits/`.`/`_`/`-` and cap the length. Unicode letters
         * (including Chinese) stay valid.
         */
        fun sanitizeName(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return null
            val cleaned = buildString {
                for (ch in trimmed) {
                    append(if (ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-') ch else '_')
                }
            }.trim('.', '_', '-')
            if (cleaned.isEmpty()) return null
            return cleaned.take(32)
        }
    }
}
