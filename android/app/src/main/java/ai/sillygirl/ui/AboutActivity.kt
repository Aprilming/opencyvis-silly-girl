package ai.sillygirl.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import ai.sillygirl.AppIconManager
import ai.sillygirl.BaseActivity
import ai.sillygirl.R
import ai.sillygirl.update.AppUpdateManager
import ai.sillygirl.update.UpdateDialogController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

class AboutActivity : BaseActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var updateController: UpdateDialogController

    private lateinit var tvUpdateSummary: TextView
    private lateinit var progressCheckUpdate: ProgressBar
    private lateinit var iconUpdateChevron: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)

        updateController = UpdateDialogController(this, scope)

        findViewById<ImageButton>(R.id.btn_back).setOnClickListener { finish() }

        // Display the currently active launcher icon variant.
        findViewById<ImageView>(R.id.img_app_icon).setImageResource(
            launcherIconRes(AppIconManager.selected(this))
        )

        val versionName = AppUpdateManager.currentVersionName(this)
        val versionCode = AppUpdateManager.currentVersionCode(this)
        findViewById<TextView>(R.id.tv_version).text =
            getString(R.string.about_version_format, versionName, versionCode)

        tvUpdateSummary = findViewById(R.id.tv_update_summary)
        progressCheckUpdate = findViewById(R.id.progress_check_update)
        iconUpdateChevron = findViewById(R.id.icon_update_chevron)

        findViewById<View>(R.id.row_check_update).setOnClickListener {
            updateController.checkForUpdate(showCheckingDialog = false) { checking, summary ->
                progressCheckUpdate.visibility = if (checking) View.VISIBLE else View.GONE
                iconUpdateChevron.visibility = if (checking) View.GONE else View.VISIBLE
                tvUpdateSummary.text = summary ?: getString(R.string.pref_check_update_summary)
            }
        }

        // GitHub Repository
        findViewById<TextView>(R.id.tv_github_url).text = AppUpdateManager.GITHUB_REPO_URL
        findViewById<View>(R.id.row_github).apply {
            setOnClickListener { openUrl(AppUpdateManager.GITHUB_REPO_URL) }
            setOnLongClickListener {
                copyToClipboard(getString(R.string.about_github_title), AppUpdateManager.GITHUB_REPO_URL)
                true
            }
        }

        // Homepage
        findViewById<TextView>(R.id.tv_homepage_url).text = AppUpdateManager.HOMEPAGE_URL
        findViewById<View>(R.id.row_homepage).apply {
            setOnClickListener { openUrl(AppUpdateManager.HOMEPAGE_URL) }
            setOnLongClickListener {
                copyToClipboard(getString(R.string.about_homepage_title), AppUpdateManager.HOMEPAGE_URL)
                true
            }
        }

        // Contact Email
        findViewById<TextView>(R.id.tv_email).text = AppUpdateManager.CONTACT_EMAIL
        findViewById<View>(R.id.row_email).apply {
            setOnClickListener { openEmail(AppUpdateManager.CONTACT_EMAIL) }
            setOnLongClickListener {
                copyToClipboard(getString(R.string.about_email_title), AppUpdateManager.CONTACT_EMAIL)
                true
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateController.resumePendingInstallIfPermitted()
    }

    override fun onDestroy() {
        updateController.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            copyToClipboard(url, url)
        }
    }

    private fun openEmail(email: String) {
        try {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$email"))
            startActivity(intent)
        } catch (_: Exception) {
            copyToClipboard(getString(R.string.about_email_title), email)
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, getString(R.string.about_copied, text), Toast.LENGTH_SHORT).show()
    }

    private fun launcherIconRes(variant: Int): Int = when (variant) {
        1 -> R.mipmap.ic_launcher_v1
        2 -> R.mipmap.ic_launcher_v2
        3 -> R.mipmap.ic_launcher_v3
        4 -> R.mipmap.ic_launcher_v4
        5 -> R.mipmap.ic_launcher_v5
        6 -> R.mipmap.ic_launcher_v6
        7 -> R.mipmap.ic_launcher_v7
        8 -> R.mipmap.ic_launcher_v8
        else -> R.mipmap.ic_launcher_v5
    }
}
