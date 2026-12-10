package ai.sillygirl.sandbox

import android.content.Context
import android.util.Log
import java.io.File

/**
 * The single place a shell's `/var/sillygirl` bind mounts are decided — for
 * the agent's shells and the interactive terminal alike.
 *
 * Per-session directories live only in the argv of the shell that owns them.
 * The process-global [PRootKernel.bindMounts] keeps only genuinely global
 * directories, so one session can never change what another session sees.
 */
object SessionMounts {
    private const val TAG = "SessionMounts"

    val SESSION_SUBDIRS = listOf("attachments", "offloads", "workspace", "browser")
    val GLOBAL_SUBDIRS = listOf("shared", "memory", "skills")

    data class Built(
        val mounts: Map<String, String>,
        val skipped: List<String>,
    )

    fun sessionDir(filesDir: File, sessionId: String, subdir: String): File =
        File(filesDir, "sillygirl-sessions/$sessionId/$subdir")

    fun build(
        filesDir: File,
        sessionId: String?,
        externalMounts: List<Pair<String, String>> = emptyList(),
    ): Built {
        val candidates = linkedMapOf<String, File>()
        if (sessionId != null) {
            for (sub in SESSION_SUBDIRS) {
                candidates["/var/sillygirl/$sub"] = sessionDir(filesDir, sessionId, sub)
            }
        }
        val globalBase = File(filesDir, "sillygirl-global")
        for (sub in GLOBAL_SUBDIRS) candidates["/var/sillygirl/$sub"] = File(globalBase, sub)

        val mounts = linkedMapOf<String, String>()
        val skipped = mutableListOf<String>()
        for ((linux, dir) in candidates) {
            if (ensureDir(dir)) mounts[linux] = dir.absolutePath else skipped += linux
        }
        for ((linux, host) in externalMounts) {
            mounts[linux] = host
            if (!File(host).isDirectory) Log.w(TAG, "external mount $linux -> $host is not a directory")
        }
        if (skipped.isNotEmpty()) {
            Log.e(TAG, "skipped bind mount(s) whose host dir is unusable: $skipped")
        }
        return Built(mounts, skipped)
    }

    fun forContext(context: Context, sessionId: String?): Built {
        val external = runCatching {
            ExternalMountStore(context).toSessionMounts()
        }.getOrDefault(emptyList())
        // PRoot silently skips a bind whose guest-side target is missing.
        // Create `/var/sillygirl/mounts/<name>` for every live mount so rootfs
        // installations made before this feature work without a reinstall.
        for ((linuxPath, _) in external) {
            val name = linuxPath.removePrefix(ExternalMountStore.MOUNT_ROOT)
            if (name.isNotEmpty() && name != linuxPath) {
                ExternalMountStore.ensureMountPoint(context, name)
            }
        }
        return build(context.filesDir, sessionId, external)
    }

    fun toProotArgs(mounts: Map<String, String>): List<String> {
        val args = ArrayList<String>(mounts.size * 2)
        for ((linux, host) in mounts) {
            args += "-b"
            args += "$host:$linux"
        }
        return args
    }

    internal fun ensureDir(dir: File): Boolean {
        if (dir.isDirectory) return true
        dir.mkdirs()
        return dir.isDirectory
    }

    /** True for `/var/sillygirl/<attachments|offloads|workspace|browser>` and below. */
    fun isPerSessionPath(linuxPath: String): Boolean {
        if (!linuxPath.startsWith("/var/sillygirl/")) return false
        val sub = linuxPath.removePrefix("/var/sillygirl/").substringBefore('/')
        return sub in SESSION_SUBDIRS
    }
}
