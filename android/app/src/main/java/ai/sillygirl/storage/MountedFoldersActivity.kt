package ai.sillygirl.storage

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import androidx.core.view.isVisible
import ai.sillygirl.R
import ai.sillygirl.databinding.ActivityMountedFoldersBinding
import ai.sillygirl.databinding.ItemMountedFolderBinding
import ai.sillygirl.sandbox.ExternalMountStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings › Mount External Folders. Picks a folder through the system tree
 * picker and exposes it to every new sandbox shell at
 * `/var/sillygirl/mounts/<name>`.
 *
 * Only on-device storage can be bound: cloud providers return SAF URIs with no
 * POSIX path, so they are rejected before the name prompt.
 */
class MountedFoldersActivity : BaseActivity() {

    private lateinit var binding: ActivityMountedFoldersBinding
    private lateinit var store: ExternalMountStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onPicked(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMountedFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = ExternalMountStore(this)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnAdd.setOnClickListener { startAdd() }
        binding.cardAllFiles.setOnClickListener { openAllFilesSettings() }
    }

    override fun onResume() {
        super.onResume()
        binding.cardAllFiles.isVisible = !hasAllFilesAccess()
        refresh()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

    private fun refresh() {
        scope.launch {
            val entries = withContext(Dispatchers.IO) { store.refreshWritability() }
            render(entries)
        }
    }

    private fun render(entries: List<ExternalMountStore.Entry>) {
        binding.containerMounts.removeAllViews()
        binding.layoutEmpty.isVisible = entries.isEmpty()
        binding.containerMounts.isVisible = entries.isNotEmpty()

        entries.forEachIndexed { index, entry ->
            val row = ItemMountedFolderBinding.inflate(
                LayoutInflater.from(this), binding.containerMounts, false,
            )
            row.title.text = entry.displayName.ifBlank { entry.name }
            row.linuxPath.text = entry.linuxPath
            row.hostPath.text = entry.hostPath
            row.access.setText(
                if (entry.writable) R.string.mount_folders_read_write else R.string.mount_folders_read_only,
            )
            row.access.setTextColor(
                if (entry.writable) Color.parseColor("#34C759") else getColor(R.color.home_on_surface_muted),
            )
            row.dot.backgroundTintList = ColorStateList.valueOf(
                if (entry.writable) Color.parseColor("#34C759") else Color.parseColor("#8E8E93"),
            )
            row.root.setOnClickListener { showDetails(entry) }
            binding.containerMounts.addView(row.root)
            if (index < entries.lastIndex) addDivider()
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
        binding.containerMounts.addView(divider)
    }

    private fun startAdd() {
        if (store.entries().size >= ExternalMountStore.MAX_MOUNTS) {
            Toast.makeText(this, R.string.mount_folders_limit, Toast.LENGTH_LONG).show()
            return
        }
        runCatching { picker.launch(null) }
            .onFailure {
                Toast.makeText(this, R.string.mount_folders_picker_unavailable, Toast.LENGTH_LONG).show()
            }
    }

    private fun onPicked(uri: Uri) {
        if (uri.authority != "com.android.externalstorage.documents") {
            Toast.makeText(this, R.string.mount_folders_only_device, Toast.LENGTH_LONG).show()
            return
        }
        val fallback = runCatching {
            DocumentsContract.getTreeDocumentId(uri).substringAfter(':').substringAfterLast('/')
        }.getOrDefault("")
        promptName(
            title = getString(R.string.mount_folders_name_title),
            initial = fallback.ifBlank { getString(R.string.mount_folders_default_name) },
        ) { name ->
            scope.launch {
                val result = store.add(uri, name)
                when (result) {
                    is ExternalMountStore.AddResult.Added -> {
                        Toast.makeText(
                            this@MountedFoldersActivity,
                            getString(R.string.mount_folders_added, result.entry.name),
                            Toast.LENGTH_LONG,
                        ).show()
                        refresh()
                    }
                    ExternalMountStore.AddResult.InvalidName,
                    ExternalMountStore.AddResult.DuplicateName ->
                        Toast.makeText(this@MountedFoldersActivity, R.string.mount_folders_name_invalid, Toast.LENGTH_LONG).show()
                    ExternalMountStore.AddResult.LimitReached ->
                        Toast.makeText(this@MountedFoldersActivity, R.string.mount_folders_limit, Toast.LENGTH_LONG).show()
                    ExternalMountStore.AddResult.NotResolvable ->
                        Toast.makeText(this@MountedFoldersActivity, R.string.mount_folders_resolve_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showDetails(entry: ExternalMountStore.Entry) {
        AlertDialog.Builder(this)
            .setTitle(entry.displayName.ifBlank { entry.name })
            .setMessage(
                getString(
                    R.string.mount_folders_details,
                    entry.name,
                    entry.linuxPath,
                    entry.hostPath,
                    getString(
                        if (entry.writable) R.string.mount_folders_read_write
                        else R.string.mount_folders_read_only,
                    ),
                ),
            )
            .setPositiveButton(R.string.mount_folders_rename) { _, _ ->
                promptName(getString(R.string.mount_folders_rename), entry.name) { name ->
                    val ok = store.rename(entry.id, name)
                    if (ok) refresh() else Toast.makeText(
                        this, R.string.mount_folders_name_invalid, Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .setNeutralButton(R.string.mount_folders_remove) { _, _ -> confirmRemove(entry) }
            .setNegativeButton(R.string.storage_ok, null)
            .show()
    }

    private fun confirmRemove(entry: ExternalMountStore.Entry) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.mount_folders_remove_title, entry.name))
            .setMessage(R.string.mount_folders_remove_message)
            .setPositiveButton(R.string.mount_folders_remove) { _, _ ->
                store.remove(entry.id)
                Toast.makeText(
                    this, getString(R.string.mount_folders_removed, entry.name), Toast.LENGTH_SHORT,
                ).show()
                refresh()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun promptName(title: String, initial: String, onDone: (String) -> Unit) {
        val input = EditText(this).apply {
            setSingleLine(true)
            setText(initial)
            setSelectAllOnFocus(true)
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(R.string.storage_ok) { _, _ -> onDone(input.text.toString()) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).toInt()

    private fun openAllFilesSettings() {
        val appIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivity(appIntent)
        } catch (_: ActivityNotFoundException) {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        }
    }
}
