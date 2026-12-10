package ai.sillygirl.sandbox

import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import ai.sillygirl.R
import ai.sillygirl.databinding.ActivityRootfsFilesBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

/**
 * Read-only file browser for the Alpine rootfs. Directory taps descend;
 * file taps show a text preview when the file looks textual and a
 * name/size/path summary otherwise. Nothing here writes to the guest.
 *
 * Absolute symlinks inside the rootfs (Alpine's `/bin -> /usr/bin`) point at
 * host paths when read directly, so every entry is resolved back under the
 * rootfs before its type and size are inspected, and the rootfs prefix is
 * kept as a hard boundary for navigation.
 */
class RootfsFileBrowserActivity : BaseActivity() {

    companion object {
        const val EXTRA_ROOT = "root"
        private const val PREVIEW_LIMIT_BYTES = 64L * 1024L
        private const val MAX_PREVIEW_BYTES = 512L * 1024L
    }

    private data class Location(val logicalPath: String, val realDir: File)

    private lateinit var binding: ActivityRootfsFilesBinding
    private lateinit var rootDir: File
    private lateinit var canonicalRoot: String
    private lateinit var adapter: RootfsFileAdapter
    private val stack = ArrayDeque<Location>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRootfsFilesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySandboxInsets(binding.root)

        rootDir = intent.getStringExtra(EXTRA_ROOT)
            ?.let(::File)
            ?: RootfsManager.getInstance(this).rootfsDir
        canonicalRoot = runCatching { rootDir.canonicalPath }.getOrDefault(rootDir.absolutePath)

        adapter = RootfsFileAdapter { entry ->
            if (entry.isDirectory) {
                navigate(entry)
            } else {
                preview(entry)
            }
        }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        addRowDividers()

        binding.btnBack.setOnClickListener { handleBack() }
        binding.btnUp.setOnClickListener { goUp() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBack()
        })

        stack.addLast(Location("/", rootDir))
        load()
    }

    private fun addRowDividers() {
        val density = resources.displayMetrics.density
        val insetStart = (52 * density).toInt()
        val stroke = density.coerceAtLeast(1f)
        binding.list.addItemDecoration(object : androidx.recyclerview.widget.RecyclerView.ItemDecoration() {
            private val paint = android.graphics.Paint().apply {
                color = ContextCompat.getColor(this@RootfsFileBrowserActivity, R.color.settings_divider)
                strokeWidth = stroke
            }

            override fun onDrawOver(
                canvas: android.graphics.Canvas,
                parent: androidx.recyclerview.widget.RecyclerView,
                state: androidx.recyclerview.widget.RecyclerView.State,
            ) {
                for (i in 0 until parent.childCount - 1) {
                    val child = parent.getChildAt(i) ?: continue
                    val y = child.bottom.toFloat()
                    canvas.drawLine(insetStart.toFloat(), y, parent.width.toFloat(), y, paint)
                }
            }
        })
    }

    private fun handleBack() {
        if (stack.size <= 1) finish() else goUp()
    }

    private fun goUp() {
        if (stack.size > 1) {
            stack.removeLast()
            load()
        }
    }

    private fun navigate(entry: RootfsEntry) {
        val real = resolveInside(entry.file)
        if (!isInsideRoot(real)) {
            Toast.makeText(this, R.string.rootfs_files_load_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val parent = stack.last()
        val logical = when (val base = parent.logicalPath) {
            "/" -> "/${entry.file.name}"
            else -> "$base/${entry.file.name}"
        }
        stack.addLast(Location(logical, real))
        load()
    }

    private fun updateHeader() {
        val location = stack.last()
        binding.pathLabel.text = location.logicalPath
        val atRoot = stack.size <= 1
        binding.btnUp.isEnabled = !atRoot
        binding.btnUp.alpha = if (atRoot) 0.35f else 1f
    }

    private fun load() {
        updateHeader()
        val location = stack.last()
        binding.progress.visibility = View.VISIBLE
        binding.empty.visibility = View.GONE
        scope.launch {
            val entries = withContext(Dispatchers.IO) { listEntries(location.realDir) }
            binding.progress.visibility = View.GONE
            adapter.submit(entries)
            binding.empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
            binding.list.scrollToPosition(0)
        }
    }

    private fun listEntries(dir: File): List<RootfsEntry> {
        val children = dir.listFiles().orEmpty()
        return children.map { child ->
            val resolved = resolveInside(child)
            val isDirectory = resolved.isDirectory
            RootfsEntry(
                file = child,
                isDirectory = isDirectory,
                size = if (isDirectory) 0L else runCatching { resolved.length() }.getOrDefault(0L),
            )
        }.sortedWith(compareBy<RootfsEntry>({ !it.isDirectory }, { it.file.name.lowercase() }))
    }

    /**
     * Follow a symlink *within the rootfs*: an absolute link target is joined
     * onto the rootfs directory rather than the host root. Bounded depth keeps
     * a symlink loop from hanging the listing.
     */
    private fun resolveInside(file: File, depth: Int = 0): File {
        if (depth > 32) return file
        val isLink = runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
        if (!isLink) return file
        val target = runCatching { Files.readSymbolicLink(file.toPath()) }.getOrNull() ?: return file
        val next = if (target.isAbsolute) {
            File(rootDir, target.toString().trimStart('/'))
        } else {
            File(file.parentFile ?: rootDir, target.toString())
        }
        return resolveInside(next, depth + 1)
    }

    private fun isInsideRoot(file: File): Boolean {
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return canonical == canonicalRoot || canonical.startsWith(canonicalRoot + File.separator)
    }

    private fun preview(entry: RootfsEntry) {
        val target = resolveInside(entry.file)
        val length = runCatching { target.length() }.getOrDefault(0L)
        if (length > MAX_PREVIEW_BYTES) {
            Toast.makeText(this, R.string.rootfs_files_preview_too_large, Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val content = withContext(Dispatchers.IO) { readPreview(target) }
            if (content == null) {
                showInfo(entry.file, length)
            } else {
                showText(entry.file, content)
            }
        }
    }

    /** Returns null when the file is binary or unreadable. */
    private fun readPreview(file: File): String? {
        return try {
            val bytes = ByteArray(PREVIEW_LIMIT_BYTES.toInt())
            var read = 0
            file.inputStream().use { input ->
                while (read < bytes.size) {
                    val n = input.read(bytes, read, bytes.size - read)
                    if (n < 0) break
                    read += n
                }
            }
            if (read == 0) return ""
            val sample = bytes.copyOfRange(0, minOf(read, 8192))
            if (sample.any { it == 0.toByte() }) return null
            String(bytes, 0, read, Charsets.UTF_8)
        } catch (t: Throwable) {
            null
        }
    }

    private fun showText(file: File, content: String) {
        val density = resources.displayMetrics.density
        val text = TextView(this).apply {
            text = content
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(
                (16 * density).toInt(),
                (12 * density).toInt(),
                (16 * density).toInt(),
                (12 * density).toInt(),
            )
            setTextColor(ContextCompat.getColor(context, R.color.home_on_surface))
        }
        val scroll = ScrollView(this).apply { addView(text) }
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showInfo(file: File, length: Long) {
        val size = Formatter.formatFileSize(this, length)
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setMessage(getString(R.string.rootfs_files_info, size, file.absolutePath))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
