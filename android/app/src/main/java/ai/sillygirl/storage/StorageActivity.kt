package ai.sillygirl.storage

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import androidx.core.view.isVisible
import ai.sillygirl.R
import ai.sillygirl.databinding.ActivityStorageBinding
import ai.sillygirl.databinding.ItemStorageRowBinding
import ai.sillygirl.databinding.ItemStorageSessionBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Settings › Storage. Shows what the app container is using and offers the
 * two safe cleanups: caches and shell temporary files. Session files can be
 * cleared per row without deleting the conversation.
 */
class StorageActivity : BaseActivity() {

    private lateinit var binding: ActivityStorageBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var repository: StorageRepository
    private var busy = false
    private var snapshot: StorageRepository.Snapshot? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStorageBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repository = StorageRepository(this)

        binding.btnBack.setOnClickListener { finish() }
        binding.cardClearLogs.setOnClickListener {
            confirmClearLogs()
        }
        binding.cardClearTemp.setOnClickListener {
            confirmClearTemp()
        }
        load()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun load() {
        if (busy) return
        busy = true
        binding.progress.isVisible = true
        binding.textCalculating.isVisible = true
        binding.textError.isVisible = false
        scope.launch {
            val result = runCatching { repository.scan() }
            busy = false
            binding.progress.isVisible = false
            binding.textCalculating.isVisible = false
            result.onSuccess {
                snapshot = it
                binding.content.isVisible = true
                render(it)
            }.onFailure {
                binding.content.isVisible = false
                binding.textError.isVisible = true
            }
        }
    }

    private fun render(snapshot: StorageRepository.Snapshot) {
        val ctx = this
        binding.containerOverview.removeAllViews()
        val rows = listOf(
            Triple(R.string.storage_shell_container, snapshot.shell, Color.parseColor("#8E8E93")),
            Triple(R.string.storage_database, snapshot.database, Color.parseColor("#007AFF")),
            Triple(R.string.storage_session_files, snapshot.sessions, Color.parseColor("#5856D6")),
            Triple(R.string.storage_logs_caches, snapshot.logsCaches, Color.parseColor("#FF9500")),
            Triple(R.string.storage_temp_files, snapshot.temp, Color.parseColor("#30B0C7")),
            Triple(R.string.storage_other, snapshot.other, Color.parseColor("#C7C7CC")),
        )
        rows.forEachIndexed { index, (labelRes, bytes, color) ->
            val row = ItemStorageRowBinding.inflate(LayoutInflater.from(this), binding.containerOverview, false)
            row.label.setText(labelRes)
            row.value.text = StorageRepository.format(ctx, bytes)
            row.dot.backgroundTintList = ColorStateList.valueOf(color)
            binding.containerOverview.addView(row.root)
            if (index < rows.lastIndex) addDivider(binding.containerOverview)
        }
        binding.textTotal.text = StorageRepository.format(ctx, snapshot.total)

        binding.containerSessions.removeAllViews()
        binding.textSessionsEmpty.isVisible = snapshot.sessionRows.isEmpty()
        snapshot.sessionRows.forEachIndexed { index, session ->
            val row = ItemStorageSessionBinding.inflate(
                LayoutInflater.from(this), binding.containerSessions, false,
            )
            row.title.text = sessionTitle(session.id)
            row.subtitle.text = getString(R.string.storage_session_path, session.id)
            row.value.text = StorageRepository.format(ctx, session.size)
            row.root.setOnClickListener { confirmClearSession(session) }
            binding.containerSessions.addView(row.root)
            if (index < snapshot.sessionRows.lastIndex) addDivider(binding.containerSessions)
        }
    }

    private fun sessionTitle(id: String): String =
        if (id == "default") getString(R.string.storage_session_default) else id

    private fun addDivider(container: android.widget.LinearLayout) {
        val divider = View(this)
        val height = (resources.displayMetrics.density * 1).toInt().coerceAtLeast(1)
        divider.layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, height,
        ).apply {
            marginStart = (38 * resources.displayMetrics.density).toInt()
            marginEnd = (16 * resources.displayMetrics.density).toInt()
        }
        divider.setBackgroundColor(getColor(R.color.settings_divider))
        container.addView(divider)
    }

    private fun confirmClearLogs() {
        AlertDialog.Builder(this)
            .setTitle(R.string.storage_clear_logs_confirm_title)
            .setMessage(R.string.storage_clear_logs_confirm_message)
            .setPositiveButton(R.string.storage_clear_confirm) { _, _ -> clearLogs() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun confirmClearTemp() {
        AlertDialog.Builder(this)
            .setTitle(R.string.storage_clear_temp_confirm_title)
            .setMessage(R.string.storage_clear_temp_confirm_message)
            .setPositiveButton(R.string.storage_clear_confirm) { _, _ -> clearTemp() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun confirmClearSession(session: StorageRepository.SessionRow) {
        val size = StorageRepository.format(this, session.size)
        AlertDialog.Builder(this)
            .setTitle(R.string.storage_clear_session_title)
            .setMessage(getString(R.string.storage_clear_session_message, sessionTitle(session.id), size))
            .setPositiveButton(R.string.storage_clear_confirm) { _, _ -> clearSession(session.id) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun clearLogs() = runCleanup {
        repository.clearLogsAndCaches()
    }

    private fun clearTemp() = runCleanup {
        repository.clearTemporaryFiles()
    }

    private fun clearSession(sessionId: String) = runCleanup {
        repository.clearSessionFiles(sessionId)
    }

    private fun runCleanup(block: suspend () -> StorageRepository.CleanupResult) {
        if (busy) return
        busy = true
        scope.launch {
            val result = runCatching { block() }
            busy = false
            result.onSuccess { cleanup ->
                val freed = StorageRepository.format(this@StorageActivity, cleanup.freed)
                val message = if (cleanup.failed > 0) {
                    getString(R.string.storage_cleared_partial, freed, cleanup.failed)
                } else {
                    getString(R.string.storage_cleared, freed)
                }
                Toast.makeText(this@StorageActivity, message, Toast.LENGTH_LONG).show()
                load()
            }.onFailure {
                Toast.makeText(this@StorageActivity, R.string.storage_clean_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
}
