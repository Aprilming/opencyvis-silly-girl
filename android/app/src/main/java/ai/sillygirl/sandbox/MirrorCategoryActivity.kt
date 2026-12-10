package ai.sillygirl.sandbox

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import ai.sillygirl.BaseActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import ai.sillygirl.R
import ai.sillygirl.databinding.ActivityMirrorCategoryBinding
import ai.sillygirl.databinding.ItemMirrorRowBinding

/**
 * Per-category mirror picker: switch the mirror on, pick one from the list,
 * and run a latency test. Mirrors write the guest's apk/pip/npm config files.
 */
class MirrorCategoryActivity : BaseActivity() {

    companion object {
        const val EXTRA_CATEGORY = "category"
    }

    private lateinit var binding: ActivityMirrorCategoryBinding
    private lateinit var category: MirrorCategory
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var testing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMirrorCategoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySandboxInsets(binding.root)

        category = MirrorCategory.fromKey(intent.getStringExtra(EXTRA_CATEGORY))
            ?: MirrorCategory.ALPINE
        binding.title.text = getString(R.string.mirror_detail_title, categoryLabel())
        binding.btnBack.setOnClickListener { finish() }

        MirrorManager.ensureLoaded(this)

        binding.switchUse.setOnCheckedChangeListener { _, checked ->
            if (checked && MirrorManager.selectedMirror(this, category) == null) {
                // Enable with a sensible default: the fastest healthy mirror,
                // or the first non-official entry.
                val fallback = MirrorManager.fastestResult(category)?.mirror
                    ?: MirrorCatalog.mirrors(category).firstOrNull { !it.isOfficial }
                    ?: MirrorCatalog.mirrors(category).firstOrNull()
                fallback?.let { MirrorManager.select(this, it) }
            }
            MirrorManager.setUseCustom(this, category, checked)
            toast(
                if (checked) R.string.mirror_applied else R.string.mirror_restored,
            )
            render()
        }

        binding.rowTest.setOnClickListener { runTest() }

        render()
    }

    private fun categoryLabel(): String = getString(
        when (category) {
            MirrorCategory.ALPINE -> R.string.rootfs_mirror_alpine
            MirrorCategory.PIP -> R.string.rootfs_mirror_pip
            MirrorCategory.NPM -> R.string.rootfs_mirror_npm
        },
    )

    private fun runTest() {
        if (testing) return
        testing = true
        binding.rowTest.isEnabled = false
        binding.textTest.setText(R.string.mirror_testing)
        binding.testProgress.visibility = View.VISIBLE
        binding.testProgress.progress = 0
        scope.launch {
            runCatching {
                MirrorManager.runSpeedTest(this@MirrorCategoryActivity, category) { fraction ->
                    binding.testProgress.progress = (fraction * 100).toInt()
                }
            }
            testing = false
            binding.rowTest.isEnabled = true
            binding.textTest.setText(R.string.mirror_test_speed)
            binding.testProgress.visibility = View.GONE
            render()
        }
    }

    private fun render() {
        val savedScroll = binding.scroll.scrollY
        val useCustom = MirrorManager.isUseCustom(this, category)
        binding.switchUse.setOnCheckedChangeListener(null)
        binding.switchUse.isChecked = useCustom
        binding.switchUse.setOnCheckedChangeListener { _, checked ->
            if (checked && MirrorManager.selectedMirror(this, category) == null) {
                val fallback = MirrorManager.fastestResult(category)?.mirror
                    ?: MirrorCatalog.mirrors(category).firstOrNull { !it.isOfficial }
                    ?: MirrorCatalog.mirrors(category).firstOrNull()
                fallback?.let { MirrorManager.select(this, it) }
            }
            MirrorManager.setUseCustom(this, category, checked)
            toast(if (checked) R.string.mirror_applied else R.string.mirror_restored)
            render()
        }

        val selected = MirrorManager.selectedMirror(this, category)
        binding.currentName.text = selected?.name ?: getString(R.string.mirror_official_default)
        binding.currentUrl.text = selected?.baseURL ?: officialUrl()

        val results = MirrorManager.results(category)
        val rows = if (results.isEmpty()) {
            MirrorCatalog.mirrors(category).map { MirrorTestResult(it, null) }
        } else {
            results
        }
        binding.sectionListTitle.setText(
            if (results.isEmpty()) R.string.mirror_section_mirrors else R.string.mirror_section_results,
        )

        binding.containerMirrors.removeAllViews()
        val selectedId = selected?.id
        rows.forEachIndexed { index, result ->
            val row = ItemMirrorRowBinding.inflate(
                LayoutInflater.from(this),
                binding.containerMirrors,
                false,
            )
            bindRow(row, result, isSelected = result.mirror.id == selectedId)
            row.root.setOnClickListener {
                MirrorManager.select(this, result.mirror)
                if (binding.switchUse.isChecked) {
                    MirrorManager.setUseCustom(this, category, true)
                }
                render()
            }
            binding.containerMirrors.addView(row.root)
            if (index < rows.lastIndex) addDivider()
        }

        // Rebuilding the rows can make ScrollView chase the focused switch;
        // keep the user where they were.
        binding.scroll.post { binding.scroll.scrollTo(0, savedScroll) }
    }

    private fun bindRow(row: ItemMirrorRowBinding, result: MirrorTestResult, isSelected: Boolean) {
        val mirror = result.mirror
        row.radio.setImageResource(
            if (isSelected) R.drawable.ic_rootfs_radio_on else R.drawable.ic_rootfs_radio_off,
        )
        row.name.text = mirror.name
        row.region.text = mirror.region
        row.url.text = mirror.baseURL
        row.officialBadge.visibility = if (mirror.isOfficial) View.VISIBLE else View.GONE

        val latency = result.latencyMs
        if (latency != null) {
            val color = when {
                latency < 200 -> 0xFF34C759.toInt()
                latency < 500 -> 0xFFFF9500.toInt()
                else -> 0xFFFF3B30.toInt()
            }
            row.latency.visibility = View.VISIBLE
            row.latency.text = "${latency}ms"
            row.latency.setTextColor(color)
        } else if (result.error != null) {
            row.latency.visibility = View.VISIBLE
            row.latency.text = getString(R.string.mirror_timeout)
            row.latency.setTextColor(ContextCompat.getColor(this, R.color.home_on_surface_muted))
        } else {
            row.latency.visibility = View.GONE
        }
    }

    private fun addDivider() {
        val divider = View(this)
        val height = (resources.displayMetrics.density * 1).toInt().coerceAtLeast(1)
        divider.layoutParams = ViewGroup.MarginLayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            height,
        ).apply {
            marginStart = (resources.displayMetrics.density * 50).toInt()
        }
        divider.setBackgroundColor(ContextCompat.getColor(this, R.color.settings_divider))
        binding.containerMirrors.addView(divider)
    }

    private fun officialUrl(): String = when (category) {
        MirrorCategory.ALPINE -> MirrorCatalog.alpineMirrors.first().baseURL
        MirrorCategory.PIP -> MirrorCatalog.pipMirrors.first().baseURL
        MirrorCategory.NPM -> MirrorCatalog.npmMirrors.first().baseURL
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
