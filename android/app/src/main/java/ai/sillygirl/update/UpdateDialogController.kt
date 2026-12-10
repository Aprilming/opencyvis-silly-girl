package ai.sillygirl.update

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Coordinates the interactive GitHub update flow (check -> release notes ->
 * download progress -> unknown-sources permission -> APK install).
 */
class UpdateDialogController(
    private val activity: Activity,
    private val scope: CoroutineScope,
) {
    private var activeJob: Job? = null
    private var pendingInstallFile: File? = null

    fun checkForUpdate(
        showCheckingDialog: Boolean = true,
        onStateChange: ((checking: Boolean, summary: String?) -> Unit)? = null,
    ) {
        if (activeJob?.isActive == true) return

        var checkingDialog: AlertDialog? = null
        if (showCheckingDialog && !activity.isFinishing && !activity.isDestroyed) {
            val dp = activity.resources.displayMetrics.density
            val container = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding((24 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt(), (20 * dp).toInt())
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val spinner = ProgressBar(activity).apply {
                isIndeterminate = true
                layoutParams = LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt())
            }
            val label = TextView(activity).apply {
                text = activity.getString(R.string.update_checking)
                textSize = 15f
                setPadding((16 * dp).toInt(), 0, 0, 0)
            }
            container.addView(spinner)
            container.addView(label)

            checkingDialog = AlertDialog.Builder(activity)
                .setView(container)
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    activeJob?.cancel()
                }
                .setOnCancelListener {
                    activeJob?.cancel()
                }
                .show()
        }

        onStateChange?.invoke(true, activity.getString(R.string.update_checking))

        activeJob = scope.launch {
            try {
                val result = AppUpdateManager.checkForUpdate(activity)
                checkingDialog?.dismiss()
                if (activity.isFinishing || activity.isDestroyed) return@launch

                when (result) {
                    is AppUpdateManager.CheckResult.UpdateAvailable -> {
                        onStateChange?.invoke(
                            false,
                            activity.getString(R.string.update_available_summary, result.release.tagName),
                        )
                        showUpdateAvailableDialog(result)
                    }
                    is AppUpdateManager.CheckResult.UpToDate -> {
                        val msg = activity.getString(R.string.update_up_to_date, result.currentVersion)
                        onStateChange?.invoke(false, msg)
                        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                    }
                    is AppUpdateManager.CheckResult.NoReleases -> {
                        val msg = activity.getString(R.string.update_no_releases)
                        onStateChange?.invoke(false, msg)
                        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                    }
                    is AppUpdateManager.CheckResult.Error -> {
                        onStateChange?.invoke(false, null)
                        showCheckErrorDialog(result.message)
                    }
                }
            } catch (_: CancellationException) {
                checkingDialog?.dismiss()
                onStateChange?.invoke(false, null)
            }
        }
    }

    private fun showUpdateAvailableDialog(info: AppUpdateManager.CheckResult.UpdateAvailable) {
        val dp = activity.resources.displayMetrics.density
        val header = buildString {
            append(
                activity.getString(
                    R.string.update_version_transition,
                    info.currentVersion,
                    info.release.normalizedVersion,
                )
            )
            val asset = info.apkAsset
            if (asset != null) {
                append("\n")
                val sizeText = if (asset.sizeBytes > 0) {
                    " (${AppUpdateManager.formatBytes(asset.sizeBytes)})"
                } else {
                    ""
                }
                append(activity.getString(R.string.update_apk_file, asset.name + sizeText))
            }
            val notes = info.release.body.trim()
            if (notes.isNotEmpty()) {
                append("\n\n")
                append(notes)
            }
        }

        val textView = TextView(activity).apply {
            text = header
            textSize = 14f
            setLineSpacing(0f, 1.25f)
            setTextIsSelectable(true)
            setPadding((24 * dp).toInt(), (12 * dp).toInt(), (24 * dp).toInt(), (8 * dp).toInt())
        }
        val scrollView = ScrollView(activity).apply {
            addView(textView)
        }

        val builder = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.update_available_title, info.release.tagName))
            .setView(scrollView)
            .setNegativeButton(R.string.update_later, null)

        val apkAsset = info.apkAsset
        if (apkAsset != null) {
            builder.setPositiveButton(R.string.update_now) { _, _ ->
                startDownload(apkAsset, info.release.htmlUrl)
            }
            builder.setNeutralButton(R.string.update_open_github) { _, _ ->
                openUrl(info.release.htmlUrl)
            }
        } else {
            builder.setPositiveButton(R.string.update_open_github) { _, _ ->
                openUrl(info.release.htmlUrl)
            }
        }
        builder.show()
    }

    private fun showCheckErrorDialog(errorMessage: String) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.update_check_failed_title)
            .setMessage(activity.getString(R.string.update_check_failed_message, errorMessage))
            .setPositiveButton(R.string.update_retry) { _, _ ->
                checkForUpdate(showCheckingDialog = true)
            }
            .setNeutralButton(R.string.update_open_github) { _, _ ->
                openUrl(AppUpdateManager.GITHUB_RELEASES_URL)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun startDownload(asset: AppUpdateManager.ReleaseAsset, releaseHtmlUrl: String) {
        val dp = activity.resources.displayMetrics.density
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), (8 * dp).toInt())
        }
        val statusText = TextView(activity).apply {
            text = activity.getString(R.string.update_downloading_prepare)
            textSize = 14f
        }
        val progressBar = ProgressBar(
            activity,
            null,
            android.R.attr.progressBarStyleHorizontal,
        ).apply {
            isIndeterminate = true
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (12 * dp).toInt()
            }
        }
        container.addView(statusText)
        container.addView(progressBar)

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.update_downloading_title)
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                activeJob?.cancel()
            }
            .show()

        activeJob = scope.launch {
            try {
                val apkFile = AppUpdateManager.downloadApk(activity, asset) { downloaded, total ->
                    scope.launch(Dispatchers.Main) {
                        if (activity.isFinishing || activity.isDestroyed) return@launch
                        if (total > 0) {
                            val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            progressBar.isIndeterminate = false
                            progressBar.progress = percent
                            statusText.text = activity.getString(
                                R.string.update_downloading_progress,
                                percent,
                                AppUpdateManager.formatBytes(downloaded),
                                AppUpdateManager.formatBytes(total),
                            )
                        } else {
                            progressBar.isIndeterminate = true
                            statusText.text = activity.getString(
                                R.string.update_downloading_unknown_total,
                                AppUpdateManager.formatBytes(downloaded),
                            )
                        }
                    }
                }
                dialog.dismiss()
                if (!activity.isFinishing && !activity.isDestroyed) {
                    promptOrInstallApk(apkFile)
                }
            } catch (_: CancellationException) {
                dialog.dismiss()
                Toast.makeText(activity, R.string.update_download_cancelled, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                dialog.dismiss()
                if (!activity.isFinishing && !activity.isDestroyed) {
                    withContext(Dispatchers.Main) {
                        AlertDialog.Builder(activity)
                            .setTitle(R.string.update_download_failed_title)
                            .setMessage(
                                activity.getString(
                                    R.string.update_download_failed_message,
                                    e.message ?: e.javaClass.simpleName,
                                )
                            )
                            .setPositiveButton(R.string.update_retry) { _, _ ->
                                startDownload(asset, releaseHtmlUrl)
                            }
                            .setNeutralButton(R.string.update_open_github) { _, _ ->
                                openUrl(releaseHtmlUrl)
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                }
            }
        }
    }

    private fun promptOrInstallApk(apkFile: File) {
        if (!AppUpdateManager.canRequestPackageInstalls(activity)) {
            pendingInstallFile = apkFile
            AlertDialog.Builder(activity)
                .setTitle(R.string.update_install_permission_title)
                .setMessage(R.string.update_install_permission_message)
                .setPositiveButton(R.string.update_install_permission_grant) { _, _ ->
                    try {
                        activity.startActivity(
                            AppUpdateManager.createUnknownSourcesSettingsIntent(activity)
                        )
                    } catch (_: Exception) {
                        Toast.makeText(
                            activity,
                            R.string.update_install_failed,
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    pendingInstallFile = null
                }
                .show()
            return
        }
        launchApkInstaller(apkFile)
    }

    /**
     * Call from the host Activity/Fragment's `onResume()` so returning from
     * the system "Install unknown apps" settings screen continues installation.
     */
    fun resumePendingInstallIfPermitted() {
        val file = pendingInstallFile ?: return
        if (!file.exists()) {
            pendingInstallFile = null
            return
        }
        if (AppUpdateManager.canRequestPackageInstalls(activity)) {
            pendingInstallFile = null
            launchApkInstaller(file)
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        try {
            activity.startActivity(AppUpdateManager.createInstallApkIntent(activity, apkFile))
        } catch (e: Exception) {
            Toast.makeText(
                activity,
                activity.getString(R.string.update_install_failed_detail, e.message ?: ""),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun openUrl(url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.about_open_link_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun cancel() {
        activeJob?.cancel()
        activeJob = null
    }
}
