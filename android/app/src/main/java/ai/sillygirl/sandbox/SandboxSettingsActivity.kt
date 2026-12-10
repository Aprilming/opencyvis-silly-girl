package ai.sillygirl.sandbox

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import ai.sillygirl.BaseActivity
import ai.sillygirl.R
import ai.sillygirl.databinding.ActivitySandboxSettingsBinding
import ai.sillygirl.terminal.TerminalActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Rootfs management, laid out in the OpenMinis-style inset-grouped list:
 * status, file browsing, package mirrors, actions and an about card.
 *
 * Mirrors are managed by [MirrorManager]; it writes the guest's apk/pip/npm
 * config files and re-applies the user's choice on every sandbox boot.
 */
class SandboxSettingsActivity : BaseActivity() {

    private lateinit var binding: ActivitySandboxSettingsBinding
    private lateinit var rootfs: RootfsManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var stateJob: Job? = null
    private var rootfsBusy = false
    private var mirrorTesting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySandboxSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySandboxInsets(binding.root)

        rootfs = RootfsManager.getInstance(this)

        binding.btnDone.setOnClickListener { finish() }

        binding.rowBrowseFiles.setOnClickListener {
            if (!rootfs.isInstalled) return@setOnClickListener
            startActivity(
                Intent(this, RootfsFileBrowserActivity::class.java)
                    .putExtra(RootfsFileBrowserActivity.EXTRA_ROOT, rootfs.rootfsDir.absolutePath),
            )
        }

        binding.rowDetectMirrors.setOnClickListener { runMirrorTest() }
        binding.rowMirrorAlpine.setOnClickListener { openMirror(MirrorCategory.ALPINE) }
        binding.rowMirrorPip.setOnClickListener { openMirror(MirrorCategory.PIP) }
        binding.rowMirrorNpm.setOnClickListener { openMirror(MirrorCategory.NPM) }

        binding.rowOpenTerminal.setOnClickListener {
            if (binding.rowOpenTerminal.isEnabled) {
                startActivity(Intent(this, TerminalActivity::class.java))
            }
        }
        binding.rowReinstall.setOnClickListener { showVariantDialog(keepUserData = false) }
        binding.rowReset.setOnClickListener {
            confirm(
                getString(R.string.sandbox_reset_confirm_title),
                getString(R.string.sandbox_reset_confirm_message),
            ) { runReset(keepUserData = false) }
        }
        binding.rowResetKeep.setOnClickListener {
            confirm(
                getString(R.string.sandbox_reset_keep_confirm_title),
                getString(R.string.sandbox_reset_keep_confirm_message),
            ) { runReset(keepUserData = true) }
        }

        stateJob = scope.launch {
            rootfs.installState.collect { state ->
                when (state) {
                    is RootfsInstallState.Idle -> showIdle()
                    is RootfsInstallState.Preparing ->
                        showBusy(getString(R.string.sandbox_state_preparing), indeterminate = true)
                    is RootfsInstallState.Downloading -> {
                        if (state.totalBytes > 0L) {
                            val pct = (state.progress * 100).toInt()
                            showBusy(
                                getString(
                                    R.string.sandbox_state_downloading,
                                    pct,
                                    formatSize(state.downloadedBytes),
                                    formatSize(state.totalBytes),
                                ),
                                indeterminate = false,
                                progress = pct,
                            )
                        } else {
                            showBusy(
                                getString(R.string.sandbox_state_downloading_indeterminate),
                                indeterminate = true,
                            )
                        }
                    }
                    is RootfsInstallState.Extracting ->
                        showBusy(
                            getString(R.string.sandbox_state_extracting, (state.progress * 100).toInt()),
                            indeterminate = false,
                            progress = (state.progress * 100).toInt(),
                        )
                    is RootfsInstallState.Finalizing ->
                        showBusy(getString(R.string.sandbox_state_finalizing), indeterminate = true)
                    is RootfsInstallState.Installed -> {
                        rootfsBusy = false
                        refreshStatus()
                    }
                    is RootfsInstallState.Failed -> {
                        rootfsBusy = false
                        binding.sectionProgress.visibility = View.GONE
                        binding.statusValue.text = getString(R.string.sandbox_state_failed, state.error)
                        refreshStatus()
                    }
                }
            }
        }

        refreshStatus()

        // First creation: ask which image to install right away.
        if (!rootfs.isInstalled && savedInstanceState == null) {
            binding.root.post {
                if (!isFinishing && !rootfsBusy && !rootfs.isInstalled) {
                    showVariantDialog(keepUserData = false)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::rootfs.isInitialized && !rootfsBusy) refreshStatus()
    }

    private fun openMirror(category: MirrorCategory) {
        if (!rootfs.isInstalled) return
        startActivity(
            Intent(this, MirrorCategoryActivity::class.java)
                .putExtra(MirrorCategoryActivity.EXTRA_CATEGORY, category.key),
        )
    }

    private fun runMirrorTest() {
        if (mirrorTesting || rootfsBusy) return
        mirrorTesting = true
        binding.rowDetectMirrors.isEnabled = false
        binding.textDetectMirrors.setText(R.string.rootfs_detecting_mirrors)
        binding.mirrorTestProgress.visibility = View.VISIBLE
        binding.mirrorTestProgress.progress = 0
        scope.launch {
            runCatching {
                MirrorManager.runSpeedTest(this@SandboxSettingsActivity) { fraction ->
                    binding.mirrorTestProgress.progress = (fraction * 100).toInt()
                }
            }
            mirrorTesting = false
            binding.rowDetectMirrors.isEnabled = true
            binding.textDetectMirrors.setText(R.string.rootfs_detect_fast_mirrors)
            binding.mirrorTestProgress.visibility = View.GONE
            refreshMirrorValues()
        }
    }

    /** Ask which rootfs image to create: minimal Alpine or the dev toolchain. */
    private fun showVariantDialog(keepUserData: Boolean) {
        if (rootfsBusy) return
        val variants = arrayOf(RootfsVariant.MINIMAL, RootfsVariant.FULL)
        val labels = arrayOf(
            getString(R.string.sandbox_variant_minimal_option),
            getString(R.string.sandbox_variant_full_option),
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.sandbox_variant_title)
            .setItems(labels) { _, which ->
                val variant = variants[which]
                if (rootfs.isInstalled && !keepUserData) {
                    confirm(
                        getString(R.string.sandbox_reinstall_confirm_title),
                        getString(R.string.sandbox_reinstall_confirm_message),
                    ) { runReset(false, variant) }
                } else {
                    runReset(keepUserData, variant)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        if (rootfsBusy) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ -> action() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun runReset(
        keepUserData: Boolean,
        variant: RootfsVariant = rootfs.installedVariant ?: RootfsVariant.DEFAULT,
    ) {
        if (rootfsBusy) return
        rootfsBusy = true
        PRootKernel.resetBootState()
        runCatching { ExecutionCoordinator.sessionDidTerminate(Sandbox.DEFAULT_SESSION) }
        scope.launch {
            runCatching { rootfs.reset(keepUserData = keepUserData, variant = variant) }
                .onFailure { refreshStatus() }
        }
    }

    private fun showBusy(label: String, indeterminate: Boolean, progress: Int = 0) {
        rootfsBusy = true
        binding.sectionProgress.visibility = View.VISIBLE
        binding.progressLabel.text = label
        binding.progressInstall.isIndeterminate = indeterminate
        if (!indeterminate) binding.progressInstall.progress = progress
        setActionsEnabled(false)
    }

    private fun showIdle() {
        binding.sectionProgress.visibility = View.GONE
        refreshStatus()
    }

    private fun setActionsEnabled(enabled: Boolean) {
        for (row in listOf(
            binding.rowOpenTerminal,
            binding.rowReinstall,
            binding.rowReset,
            binding.rowResetKeep,
            binding.rowBrowseFiles,
            binding.rowDetectMirrors,
            binding.rowMirrorAlpine,
            binding.rowMirrorPip,
            binding.rowMirrorNpm,
        )) {
            row.isEnabled = enabled && row.visibility == View.VISIBLE
            row.alpha = if (row.isEnabled) 1f else 0.45f
        }
    }

    private fun refreshStatus() {
        binding.sectionProgress.visibility = View.GONE
        scope.launch {
            val installed = rootfs.isInstalled
            val variant = rootfs.installedVariant

            binding.statusValue.text = if (installed) {
                getString(R.string.rootfs_status_installed)
            } else {
                getString(R.string.rootfs_status_not_installed)
            }
            binding.statusIcon.visibility = if (installed) View.VISIBLE else View.GONE

            binding.rowSize.visibility = if (installed) View.VISIBLE else View.GONE
            binding.rowPath.visibility = if (installed) View.VISIBLE else View.GONE
            binding.sectionBrowse.visibility = if (installed) View.VISIBLE else View.GONE
            binding.sectionMirrors.visibility = if (installed) View.VISIBLE else View.GONE

            binding.dividerReset.visibility = if (installed) View.VISIBLE else View.GONE
            binding.dividerResetKeep.visibility = if (installed) View.VISIBLE else View.GONE
            binding.rowReset.visibility = if (installed) View.VISIBLE else View.GONE
            binding.rowResetKeep.visibility = if (installed) View.VISIBLE else View.GONE
            binding.rowOpenTerminal.visibility = if (installed) View.VISIBLE else View.GONE

            binding.rowReinstall.setText(
                if (installed) R.string.rootfs_reinstall else R.string.rootfs_install_rootfs,
            )
            binding.rowOpenTerminal.isEnabled = installed
            binding.rowOpenTerminal.alpha = if (installed) 1f else 0.45f

            setActionsEnabled(true)

            binding.pathValue.text = rootfs.rootfsDir.absolutePath
            if (installed) {
                binding.sizeValue.visibility = View.GONE
                binding.sizeProgress.visibility = View.VISIBLE
                val size = runCatching { rootfs.getRootfsSize() }.getOrDefault(0L)
                binding.sizeValue.text = formatSize(size)
                binding.sizeValue.visibility = View.VISIBLE
                binding.sizeProgress.visibility = View.GONE
            }

            refreshMirrorValues()
            refreshEngineStatus(installed, variant)
        }
    }

    private fun refreshMirrorValues() {
        fun valueFor(category: MirrorCategory): String {
            val active = MirrorManager.isActive(this, category)
            val selected = MirrorManager.selectedMirror(this, category)
            return if (active && selected != null) {
                selected.name
            } else {
                getString(R.string.rootfs_mirror_official)
            }
        }
        binding.mirrorAlpineValue.text = valueFor(MirrorCategory.ALPINE)
        binding.mirrorPipValue.text = valueFor(MirrorCategory.PIP)
        binding.mirrorNpmValue.text = valueFor(MirrorCategory.NPM)
    }

    private fun refreshEngineStatus(installed: Boolean, variant: RootfsVariant?) {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "?"
        val proot = rootfs.prootBinary
        val loader = File(rootfs.nativeLibDir, "libproot-loader.so")
        val engineReady = proot.exists() && loader.exists()
        if (installed && !engineReady) {
            binding.statusValue.text = getString(R.string.rootfs_engine_missing, abi)
            binding.engineStatus.visibility = View.VISIBLE
            binding.engineStatus.text = getString(
                R.string.sandbox_detail_engine,
                abi,
                if (proot.exists()) "✓" else "✗",
                if (loader.exists()) "✓" else "✗",
            )
        } else if (installed) {
            binding.engineStatus.visibility = View.VISIBLE
            binding.engineStatus.text = getString(
                R.string.sandbox_detail_engine,
                abi,
                "✓",
                "✓",
            ) + if (variant != null) {
                "\n" + getString(R.string.sandbox_detail_variant, variantLabel(variant))
            } else {
                ""
            }
        } else {
            binding.engineStatus.visibility = View.GONE
        }
    }

    private fun variantLabel(variant: RootfsVariant?): String = when (variant) {
        RootfsVariant.MINIMAL -> getString(R.string.sandbox_variant_minimal_label)
        RootfsVariant.FULL -> getString(R.string.sandbox_variant_full_label)
        null -> "-"
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 MB"
        val mb = bytes / 1024.0 / 1024.0
        return if (mb >= 1024) {
            String.format(Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
