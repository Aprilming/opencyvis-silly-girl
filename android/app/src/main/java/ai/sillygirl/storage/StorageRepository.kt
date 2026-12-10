package ai.sillygirl.storage

import android.content.Context
import android.text.format.Formatter
import ai.sillygirl.sandbox.SessionMounts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Measures and cleans the app container.
 *
 * Categories mirror the storage screen:
 *  - shell: the Alpine rootfs, excluding its `/tmp` (shown as temporary files)
 *  - database: the Room database (including -wal / -shm)
 *  - sessions: `filesDir/sillygirl-sessions`
 *  - logs & caches: `cacheDir` except the directories owned by the shell
 *  - temporary: PROot scratch, rootfs `/tmp`, and a rootfs reset backup
 *  - other: everything else in the app data dir (shared/skills/memory,
 *    SharedPreferences, WebView data, code cache …)
 *
 * Every walk is symlink-safe: a link is never followed when measuring or
 * deleting, so a workspace link cannot inflate the numbers or wipe another
 * session's files.
 */
class StorageRepository(private val context: Context) {

    data class SessionRow(val id: String, val size: Long)

    data class Snapshot(
        val shell: Long,
        val database: Long,
        val sessions: Long,
        val logsCaches: Long,
        val temp: Long,
        val other: Long,
        val total: Long,
        val sessionRows: List<SessionRow>,
    )

    data class CleanupResult(val freed: Long, val failed: Int)

    private val dataDir: File = File(context.applicationInfo.dataDir)
    private val filesDir: File = context.filesDir
    private val cacheDir: File = context.cacheDir
    private val rootfsDir = File(filesDir, "alpine-rootfs")
    private val sessionsRoot = File(filesDir, "sillygirl-sessions")
    private val globalRoot = File(filesDir, "sillygirl-global")
    private val rootfsTmp = File(rootfsDir, "tmp")
    private val prootTmp = File(cacheDir, "proot-tmp")
    private val rootfsBackup = File(cacheDir, "rootfs-backup-root")
    private val databaseDir: File =
        context.getDatabasePath("sillygirl.db").parentFile ?: File(dataDir, "databases")

    suspend fun scan(): Snapshot = withContext(Dispatchers.IO) {
        val rootfsTotal = directorySize(rootfsDir)
        val rootfsTmpSize = directorySize(rootfsTmp)
        val shell = (rootfsTotal - rootfsTmpSize).coerceAtLeast(0)

        val cacheTotal = directorySize(cacheDir)
        val prootTmpSize = directorySize(prootTmp)
        val backupSize = directorySize(rootfsBackup)
        val logsCaches = (cacheTotal - prootTmpSize - backupSize).coerceAtLeast(0)
        val temp = rootfsTmpSize + prootTmpSize + backupSize

        val sessions = directorySize(sessionsRoot)
        val global = directorySize(globalRoot)
        val database = databaseSize()

        // Everything in the data dir except the three top-level trees already
        // accounted for above; sessions/global live under filesDir, so take
        // them out of "other" as well. Clamp races (a file appearing between
        // the two walks) at zero.
        val remainder = directorySizeExcluding(
            dataDir,
            setOf(rootfsDir.absolutePath, cacheDir.absolutePath, databaseDir.absolutePath),
        )
        // The database directory was excluded from the walk wholesale; any
        // sibling file there that is not ours still belongs in "other".
        val otherInDatabaseDir = (directorySize(databaseDir) - database).coerceAtLeast(0)
        val other = (remainder - sessions - global + otherInDatabaseDir).coerceAtLeast(0)

        val total = shell + database + sessions + logsCaches + temp + other

        Snapshot(
            shell = shell,
            database = database,
            sessions = sessions,
            logsCaches = logsCaches,
            temp = temp,
            other = other,
            total = total,
            sessionRows = sessionRows(),
        )
    }

    /** Clear cache entries, leaving PROot's scratch and a reset backup alone. */
    suspend fun clearLogsAndCaches(): CleanupResult = withContext(Dispatchers.IO) {
        val keep = setOf(prootTmp.name, rootfsBackup.name)
        clearDirectory(cacheDir, keepNames = keep)
    }

    /**
     * Clear temporary files. Directory roots are kept: a running PROot process
     * may hold a socket or bind point inside them. Only ordinary files and
     * links are removed.
     */
    suspend fun clearTemporaryFiles(): CleanupResult = withContext(Dispatchers.IO) {
        var freed = 0L
        var failed = 0
        for (dir in listOf(prootTmp, rootfsTmp, rootfsBackup)) {
            val result = clearDirectory(dir, keepNames = emptySet())
            freed += result.freed
            failed += result.failed
        }
        CleanupResult(freed, failed)
    }

    /**
     * Delete a session's workspace, attachments, offloads and browser files.
     * The conversation row is untouched, and the subdirectories themselves
     * stay in place because live shells are bind-mounted onto them.
     */
    suspend fun clearSessionFiles(sessionId: String): CleanupResult = withContext(Dispatchers.IO) {
        var freed = 0L
        var failed = 0
        val sessionDir = File(sessionsRoot, sessionId)
        // Keep the four bind-mount roots, clear everything inside them, and
        // remove stray files/subdirectories the shell may have left at the top.
        val children = sessionDir.listFiles().orEmpty()
        for (child in children) {
            val isMountRoot = child.isDirectory && child.name in SessionMounts.SESSION_SUBDIRS
            val result = if (isMountRoot) {
                clearDirectory(child, keepNames = emptySet())
            } else {
                val before = sizeOf(child)
                val ok = deleteTreeNoFollow(child, deleteRoot = true)
                val after = if (child.exists()) sizeOf(child) else 0
                if (!ok || child.exists()) {
                    CleanupResult((before - after).coerceAtLeast(0), 1)
                } else {
                    CleanupResult((before - after).coerceAtLeast(0), 0)
                }
            }
            freed += result.freed
            failed += result.failed
        }
        CleanupResult(freed, failed)
    }

    private fun sessionRows(): List<SessionRow> {
        val dirs = sessionsRoot.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs
            .map { SessionRow(it.name, directorySize(it)) }
            .sortedWith(compareByDescending<SessionRow> { it.size }.thenBy { it.id })
    }

    private fun databaseSize(): Long {
        if (!databaseDir.isDirectory) return 0
        return databaseDir.listFiles()
            ?.filter { it.isFile && (it.name == "sillygirl.db" || it.name.startsWith("sillygirl.db-")) }
            ?.sumOf { it.length() }
            ?: 0L
    }

    /** Remove [dir]'s children, optionally keeping entries whose name is in [keepNames]. */
    private fun clearDirectory(dir: File, keepNames: Set<String>): CleanupResult {
        if (!dir.isDirectory || isSymlink(dir)) return CleanupResult(0, 0)
        var freed = 0L
        var failed = 0
        val children = dir.listFiles() ?: return CleanupResult(0, 0)
        for (child in children) {
            if (child.name in keepNames) continue
            val before = sizeOf(child)
            val ok = deleteTreeNoFollow(child, deleteRoot = true)
            val after = if (child.exists()) sizeOf(child) else 0
            freed += (before - after).coerceAtLeast(0)
            if (!ok || child.exists()) failed++
        }
        return CleanupResult(freed, failed)
    }

    private fun deleteTreeNoFollow(root: File, deleteRoot: Boolean): Boolean {
        val rootPath = root.toPath()
        if (!Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS)) return true
        restoreWritable(root)
        runCatching {
            Files.walkFileTree(
                rootPath,
                object : SimpleFileVisitor<java.nio.file.Path>() {
                    override fun visitFile(
                        file: java.nio.file.Path,
                        attrs: BasicFileAttributes,
                    ): java.nio.file.FileVisitResult {
                        // Leave sockets/FIFOs alone: a running shell may be
                        // using them under proot-tmp or /tmp.
                        if (!attrs.isRegularFile && !attrs.isSymbolicLink) {
                            return java.nio.file.FileVisitResult.CONTINUE
                        }
                        runCatching { Files.delete(file) }
                        return java.nio.file.FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(
                        file: java.nio.file.Path,
                        exc: java.io.IOException,
                    ): java.nio.file.FileVisitResult {
                        runCatching { Files.delete(file) }
                        return java.nio.file.FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(
                        dir: java.nio.file.Path,
                        exc: java.io.IOException?,
                    ): java.nio.file.FileVisitResult {
                        if (deleteRoot || dir != rootPath) {
                            runCatching { Files.delete(dir) }
                        }
                        return java.nio.file.FileVisitResult.CONTINUE
                    }
                },
            )
        }
        return !Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS)
    }

    /** Read-only dirs (Git pack files, apk layouts) would make deletion fail. */
    private fun restoreWritable(root: File) {
        runCatching {
            Files.walkFileTree(
                root.toPath(),
                object : SimpleFileVisitor<java.nio.file.Path>() {
                    override fun preVisitDirectory(
                        dir: java.nio.file.Path,
                        attrs: BasicFileAttributes,
                    ): java.nio.file.FileVisitResult {
                        val f = dir.toFile()
                        if (f.exists() && !f.canWrite()) runCatching { f.setWritable(true, true) }
                        return java.nio.file.FileVisitResult.CONTINUE
                    }

                    override fun visitFile(
                        file: java.nio.file.Path,
                        attrs: BasicFileAttributes,
                    ): java.nio.file.FileVisitResult {
                        if (!attrs.isSymbolicLink) {
                            val f = file.toFile()
                            if (f.exists() && !f.canWrite()) runCatching { f.setWritable(true, true) }
                        }
                        return java.nio.file.FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(
                        file: java.nio.file.Path,
                        exc: java.io.IOException,
                    ): java.nio.file.FileVisitResult = java.nio.file.FileVisitResult.CONTINUE
                },
            )
        }
    }

    companion object {

        fun format(context: Context, bytes: Long): CharSequence =
            Formatter.formatFileSize(context, bytes)

        /** Symlink-safe apparent size; a link itself contributes nothing. */
        fun directorySize(dir: File): Long = sizeOf(dir)

        private fun sizeOf(file: File): Long {
            if (!file.exists()) return 0L
            if (isSymlink(file)) return 0L
            if (file.isFile) return file.length()
            var total = 0L
            // onEnter prunes a directory symlink before the walk descends.
            file.walkTopDown()
                .onEnter { !isSymlink(it) }
                .forEach { f ->
                    if (!isSymlink(f) && f.isFile) total += f.length()
                }
            return total
        }

        private fun directorySizeExcluding(root: File, excluded: Set<String>): Long {
            if (!root.exists()) return 0L
            var total = 0L
            root.walkTopDown()
                .onEnter { !isSymlink(it) && it.absolutePath !in excluded }
                .forEach { f ->
                    if (!isSymlink(f) && f.isFile) total += f.length()
                }
            return total
        }

        private fun isSymlink(file: File): Boolean =
            runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
    }
}
