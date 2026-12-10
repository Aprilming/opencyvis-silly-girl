package ai.sillygirl.storage

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import ai.sillygirl.R
import ai.sillygirl.databinding.ActivitySharedFoldersBinding
import ai.sillygirl.databinding.ItemSharedFolderBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Settings › Shared Folders. The three directories bind-mounted into every
 * sandbox shell. Tapping a row opens a small read-only browser so the user can
 * see what the agent has written without leaving the app.
 */
class SharedFoldersActivity : BaseActivity() {

    private data class Folder(
        val titleRes: Int,
        val linuxPath: String,
        val dir: File,
        val color: Int,
        val writable: Boolean,
    )

    private lateinit var binding: ActivitySharedFoldersBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var folders: List<Folder>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySharedFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBack.setOnClickListener { finish() }

        val global = File(filesDir, "sillygirl-global")
        folders = listOf(
            Folder(
                R.string.shared_folder_shared, "/var/sillygirl/shared",
                File(global, "shared"), Color.parseColor("#007AFF"), writable = true,
            ),
            Folder(
                R.string.shared_folder_skills, "/var/sillygirl/skills",
                File(global, "skills"), Color.parseColor("#AF52DE"), writable = false,
            ),
            Folder(
                R.string.shared_folder_memory, "/var/sillygirl/memory",
                File(global, "memory"), Color.parseColor("#FF3B30"), writable = false,
            ),
        )
        renderSizes()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun renderSizes() {
        scope.launch {
            val sizes = withContext(Dispatchers.IO) {
                folders.map { StorageRepository.directorySize(it.dir) }
            }
            binding.containerFolders.removeAllViews()
            folders.forEachIndexed { index, folder ->
                val row = ItemSharedFolderBinding.inflate(
                    LayoutInflater.from(this@SharedFoldersActivity), binding.containerFolders, false,
                )
                row.title.setText(folder.titleRes)
                row.path.text = getString(
                    R.string.shared_folder_path_with_size,
                    folder.linuxPath,
                    StorageRepository.format(this@SharedFoldersActivity, sizes[index]),
                )
                row.access.setText(
                    if (folder.writable) R.string.shared_folder_read_write else R.string.shared_folder_read_only,
                )
                row.dot.backgroundTintList = ColorStateList.valueOf(folder.color)
                row.root.setOnClickListener { browse(folder.dir, folder.dir, folder.linuxPath) }
                binding.containerFolders.addView(row.root)
                if (index < folders.lastIndex) addDivider()
            }
        }
    }

    private fun addDivider() {
        val divider = View(this)
        val density = resources.displayMetrics.density
        divider.layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            (1 * density).toInt().coerceAtLeast(1),
        ).apply {
            marginStart = (38 * density).toInt()
            marginEnd = (16 * density).toInt()
        }
        divider.setBackgroundColor(getColor(R.color.settings_divider))
        binding.containerFolders.addView(divider)
    }

    private fun browse(dir: File, hostBase: File, linuxBase: String) {
        val entries = dir.listFiles()
        if (entries == null) {
            Toast.makeText(this, R.string.shared_folder_unreadable, Toast.LENGTH_SHORT).show()
            return
        }
        val sorted = entries.sortedWith(
            compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }),
        )
        val relative = dir.absolutePath
            .removePrefix(hostBase.absolutePath)
            .trimStart('/')
        val title = if (relative.isEmpty()) linuxBase else "$linuxBase/$relative"

        if (sorted.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(R.string.shared_folder_empty)
                .setPositiveButton(R.string.storage_ok, null)
                .show()
            return
        }

        val shown = sorted.take(MAX_ENTRIES)
        val labels = shown.map { file ->
            if (file.isDirectory) {
                getString(R.string.shared_folder_entry_dir, file.name)
            } else {
                getString(
                    R.string.shared_folder_entry_file,
                    file.name,
                    StorageRepository.format(this, file.length()),
                )
            }
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, which ->
                val picked = shown[which]
                if (picked.isDirectory) browse(picked, hostBase, linuxBase) else showFile(picked, hostBase, linuxBase)
            }
            .setPositiveButton(R.string.shared_folder_copy_path) { _, _ ->
                copyPath(dir.absolutePath)
            }
            .setNegativeButton(R.string.storage_ok, null)
            .show()
    }

    private fun showFile(file: File, hostBase: File, linuxBase: String) {
        val relative = file.absolutePath
            .removePrefix(hostBase.absolutePath)
            .trimStart('/')
        val linuxPath = if (relative.isEmpty()) linuxBase else "$linuxBase/$relative"
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setMessage(
                getString(
                    R.string.shared_folder_file_details,
                    StorageRepository.format(this, file.length()),
                    linuxPath,
                ),
            )
            .setPositiveButton(R.string.shared_folder_copy_path) { _, _ -> copyPath(linuxPath) }
            .setNegativeButton(R.string.storage_ok, null)
            .show()
    }

    private fun copyPath(path: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("path", path))
        Toast.makeText(this, R.string.shared_folder_copied, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val MAX_ENTRIES = 300
    }
}
