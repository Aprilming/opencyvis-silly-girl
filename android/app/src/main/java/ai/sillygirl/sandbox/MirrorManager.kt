package ai.sillygirl.sandbox

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Package mirrors for the Alpine sandbox, ported from OpenMinis
 * (ui/sandbox/MirrorSettingsScreen.kt + ios/Views/Rootfs/MirrorSpeedTestView.swift).
 *
 * The rootfs ships pointing at the official CDN. Users in mainland China can
 * pick a nearby mirror for apk, pip and npm, and a speed test ranks the
 * candidates by HEAD latency. Selections live in SharedPreferences and are
 * re-applied after every boot because [RootfsManager.applyDefaultMountOverlay]
 * restores the shipped config files.
 */
enum class MirrorCategory(
    val key: String,
    val configPath: String,
) {
    ALPINE("alpine", "etc/apk/repositories"),
    PIP("pip", "etc/pip/pip.conf"),
    NPM("npm", "root/.npmrc");

    companion object {
        fun fromKey(key: String?): MirrorCategory? =
            entries.firstOrNull { it.key == key?.trim()?.lowercase() }
    }
}

data class MirrorEntry(
    val id: String,
    val name: String,
    val baseURL: String,
    val category: MirrorCategory,
    val region: String,
    val isOfficial: Boolean = false,
)

data class MirrorTestResult(
    val mirror: MirrorEntry,
    /** null when the probe failed or timed out. */
    val latencyMs: Int?,
    val error: String? = null,
) {
    val isSuccess: Boolean get() = latencyMs != null
}

object MirrorCatalog {

    private fun alpine(id: String, name: String, url: String, region: String, official: Boolean = false) =
        MirrorEntry("alpine.$id", name, url, MirrorCategory.ALPINE, region, official)

    private fun pip(id: String, name: String, url: String, region: String, official: Boolean = false) =
        MirrorEntry("pip.$id", name, url, MirrorCategory.PIP, region, official)

    private fun npm(id: String, name: String, url: String, region: String, official: Boolean = false) =
        MirrorEntry("npm.$id", name, url, MirrorCategory.NPM, region, official)

    val alpineMirrors = listOf(
        alpine("official", "Official CDN", "https://dl-cdn.alpinelinux.org/alpine/", "Global", official = true),
        alpine("tuna", "Tsinghua TUNA", "https://mirrors.tuna.tsinghua.edu.cn/alpine/", "China"),
        alpine("aliyun", "Alibaba", "https://mirrors.aliyun.com/alpine/", "China"),
        alpine("ustc", "USTC", "https://mirrors.ustc.edu.cn/alpine/", "China"),
        alpine("huawei", "Huawei", "https://repo.huaweicloud.com/alpine/", "China"),
        alpine("tencent", "Tencent", "https://mirrors.cloud.tencent.com/alpine/", "China"),
        alpine("leaseweb", "LEASEWEB UK", "https://mirror.leaseweb.com/alpine/", "Europe"),
        alpine("rwth", "RWTH Germany", "https://ftp.halifax.rwth-aachen.de/alpine/", "Europe"),
        alpine("jaist", "JAIST Japan", "https://ftp.jaist.ac.jp/pub/Linux/alpine/", "Asia"),
        alpine("kakao", "Kakao Korea", "https://mirror.kakao.com/alpine/", "Asia"),
    )

    val pipMirrors = listOf(
        pip("official", "Official PyPI", "https://pypi.org/simple/", "Global", official = true),
        pip("tuna", "Tsinghua TUNA", "https://pypi.tuna.tsinghua.edu.cn/simple/", "China"),
        pip("aliyun", "Alibaba", "https://mirrors.aliyun.com/pypi/simple/", "China"),
        pip("ustc", "USTC", "https://mirrors.ustc.edu.cn/pypi/web/simple/", "China"),
        pip("huawei", "Huawei", "https://repo.huaweicloud.com/repository/pypi/simple/", "China"),
        pip("tencent", "Tencent", "https://mirrors.cloud.tencent.com/pypi/simple/", "China"),
    )

    val npmMirrors = listOf(
        npm("official", "Official npm", "https://registry.npmjs.org/", "Global", official = true),
        npm("npmmirror", "npmmirror", "https://registry.npmmirror.com/", "China"),
        npm("huawei", "Huawei", "https://repo.huaweicloud.com/repository/npm/", "China"),
        npm("tencent", "Tencent", "https://mirrors.cloud.tencent.com/npm/", "China"),
    )

    val allMirrors: List<MirrorEntry> = alpineMirrors + pipMirrors + npmMirrors

    fun mirrors(category: MirrorCategory): List<MirrorEntry> = when (category) {
        MirrorCategory.ALPINE -> alpineMirrors
        MirrorCategory.PIP -> pipMirrors
        MirrorCategory.NPM -> npmMirrors
    }

    fun findById(id: String?): MirrorEntry? = allMirrors.firstOrNull { it.id == id }

    fun findByBaseURL(baseURL: String?): MirrorEntry? = allMirrors.firstOrNull { it.baseURL == baseURL }
}

object MirrorManager {

    private const val TAG = "MirrorManager"
    private const val PREFS = "mirror_settings"
    private const val KEY_SELECTED = "mirror.selected."
    private const val KEY_USE_CUSTOM = "mirror.useCustom."

    /**
     * Alpine repository branch used for probes and for the repositories file.
     * The bundled rootfs is 3.21.x today; read the release marker so a future
     * rootfs upgrade doesn't silently leave the mirror pointing at a stale tree.
     */
    private const val DEFAULT_ALPINE_BRANCH = "v3.21"

    private val httpClient = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private val selectedIds = HashMap<MirrorCategory, String>()
    private val useCustom = HashMap<MirrorCategory, Boolean>()

    /** Latest per-category probe results, newest first by latency. */
    private val testResults = HashMap<MirrorCategory, List<MirrorTestResult>>()

    @Volatile
    private var loaded = false

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded) return
        val p = prefs(context)
        for (category in MirrorCategory.entries) {
            MirrorCatalog.findByBaseURL(p.getString(KEY_SELECTED + category.key, null))?.let {
                selectedIds[category] = it.id
            }
            useCustom[category] = p.getBoolean(KEY_USE_CUSTOM + category.key, false)
        }
        loaded = true
    }

    private fun persist(context: Context, category: MirrorCategory) {
        val editor = prefs(context).edit()
        val entry = MirrorCatalog.findById(selectedIds[category])
        if (entry != null) editor.putString(KEY_SELECTED + category.key, entry.baseURL)
        editor.putBoolean(KEY_USE_CUSTOM + category.key, useCustom[category] == true)
        editor.apply()
    }

    @Synchronized
    fun selectedMirror(context: Context, category: MirrorCategory): MirrorEntry? {
        ensureLoaded(context)
        return MirrorCatalog.findById(selectedIds[category])
    }

    @Synchronized
    fun isActive(context: Context, category: MirrorCategory): Boolean {
        ensureLoaded(context)
        return useCustom[category] == true && selectedIds[category] != null
    }

    @Synchronized
    fun isUseCustom(context: Context, category: MirrorCategory): Boolean {
        ensureLoaded(context)
        return useCustom[category] == true
    }

    @Synchronized
    fun results(category: MirrorCategory): List<MirrorTestResult> =
        testResults[category].orEmpty()

    @Synchronized
    fun fastestResult(category: MirrorCategory): MirrorTestResult? =
        testResults[category]?.firstOrNull { it.isSuccess }

    /** Choose a mirror without toggling it on. Persisted. */
    @Synchronized
    fun select(context: Context, mirror: MirrorEntry) {
        ensureLoaded(context)
        selectedIds[mirror.category] = mirror.id
        persist(context, mirror.category)
    }

    /**
     * Turn the selected mirror on or off. Enabling writes the config file;
     * disabling restores the shipped file from the `.bak` backup.
     */
    fun setUseCustom(context: Context, category: MirrorCategory, enabled: Boolean) {
        synchronized(this) {
            ensureLoaded(context)
            useCustom[category] = enabled
            persist(context, category)
        }
        if (enabled) {
            applyMirror(context, category)
        } else {
            restoreOfficial(context, category)
        }
    }

    // ── Speed test ──────────────────────────────────────────────────────────

    /**
     * Probe every mirror for [category] (or all categories when null).
     * [onProgress] receives 0..1 and is invoked from the calling coroutine
     * context; results are stored for [results] / [fastestResult].
     */
    suspend fun runSpeedTest(
        context: Context,
        category: MirrorCategory? = null,
        onProgress: (Float) -> Unit = {},
    ): Map<MirrorCategory, List<MirrorTestResult>> {
        ensureLoaded(context)
        val all = if (category == null) MirrorCatalog.allMirrors else MirrorCatalog.mirrors(category)
        val total = all.size.coerceAtLeast(1)
        var completed = 0

        // Probes run on IO; progress is reported here, on the caller's
        // dispatcher, so the UI can touch views directly.
        val bundles = coroutineScope {
            val deferred = all.map { mirror ->
                async(Dispatchers.IO) { testMirror(context, mirror) }
            }
            buildList {
                for (job in deferred) {
                    add(job.await())
                    completed++
                    onProgress(completed.toFloat() / total)
                }
            }
        }

        val grouped = bundles
            .groupBy { it.mirror.category }
            .mapValues { (_, list) -> list.sortedWith(latencyOrder) }

        synchronized(this) {
            testResults.putAll(grouped)
            // First run: remember the fastest mirror but leave it disabled;
            // the user explicitly turns it on from the category screen.
            for ((cat, list) in grouped) {
                if (selectedIds[cat] == null) {
                    list.firstOrNull { it.isSuccess }?.let { fastest ->
                        selectedIds[cat] = fastest.mirror.id
                        persist(context, cat)
                    }
                }
            }
        }
        return grouped
    }

    private val latencyOrder = Comparator<MirrorTestResult> { a, b ->
        when {
            a.latencyMs != null && b.latencyMs != null -> a.latencyMs.compareTo(b.latencyMs)
            a.latencyMs != null -> -1
            b.latencyMs != null -> 1
            else -> 0
        }
    }

    private fun testMirror(context: Context, mirror: MirrorEntry): MirrorTestResult {
        val url = probeUrl(context, mirror)
        return try {
            val request = Request.Builder().url(url).head().build()
            val start = System.nanoTime()
            httpClient.newCall(request).execute().use { response ->
                val elapsed = ((System.nanoTime() - start) / 1_000_000L).toInt()
                if (response.code >= 400) {
                    MirrorTestResult(mirror, null, "HTTP ${response.code}")
                } else {
                    MirrorTestResult(mirror, elapsed)
                }
            }
        } catch (t: Throwable) {
            MirrorTestResult(mirror, null, t.message ?: t.javaClass.simpleName)
        }
    }

    private fun probeUrl(context: Context, mirror: MirrorEntry): String = when (mirror.category) {
        MirrorCategory.ALPINE -> mirror.baseURL + alpineBranch(context) +
            "/main/aarch64/APKINDEX.tar.gz"
        else -> mirror.baseURL
    }

    // ── Apply ───────────────────────────────────────────────────────────────

    /**
     * Re-apply every mirror the user has switched on. Called after the
     * default-mount overlay on each boot, because that overlay overwrites the
     * shipped pip.conf and would otherwise undo the user's choice.
     */
    fun applyAllActiveMirrors(context: Context) {
        ensureLoaded(context)
        for (category in MirrorCategory.entries) {
            synchronized(this) {
                if (useCustom[category] != true || selectedIds[category] == null) return@synchronized
            }
            applyMirror(context, category)
        }
    }

    private fun applyMirror(context: Context, category: MirrorCategory) {
        val mirror = synchronized(this) {
            ensureLoaded(context)
            MirrorCatalog.findById(selectedIds[category])
        } ?: return

        val rootfs = RootfsManager.getInstance(context).rootfsDir
        if (!rootfs.isDirectory) {
            Log.w(TAG, "rootfs missing; skip applying ${category.key}")
            return
        }
        val configFile = File(rootfs, category.configPath)
        val backupFile = File(rootfs, category.configPath + ".bak")
        try {
            if (!backupFile.exists() && configFile.exists()) {
                configFile.copyTo(backupFile, overwrite = false)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to back up ${category.configPath}: ${t.message}")
        }

        val content = when (category) {
            MirrorCategory.ALPINE -> {
                val branch = alpineBranch(context)
                "${mirror.baseURL}$branch/main\n${mirror.baseURL}$branch/community\n"
            }

            MirrorCategory.PIP -> {
                val host = runCatching { URI(mirror.baseURL).host.orEmpty() }.getOrDefault("")
                buildString {
                    append("[global]\n")
                    append("break-system-packages = true\n")
                    append("index-url = ").append(mirror.baseURL).append('\n')
                    if (host.isNotEmpty()) append("trusted-host = ").append(host).append('\n')
                }
            }

            MirrorCategory.NPM -> "registry=${mirror.baseURL}\n"
        }

        try {
            configFile.parentFile?.mkdirs()
            configFile.writeText(content)
            Log.i(TAG, "Applied ${mirror.name} to ${category.configPath}")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to write ${category.configPath}: ${t.message}")
        }
    }

    private fun restoreOfficial(context: Context, category: MirrorCategory) {
        val rootfs = RootfsManager.getInstance(context).rootfsDir
        val configFile = File(rootfs, category.configPath)
        val backupFile = File(rootfs, category.configPath + ".bak")
        if (!backupFile.exists()) return
        try {
            if (configFile.exists()) configFile.delete()
            backupFile.copyTo(configFile, overwrite = true)
            Log.i(TAG, "Restored ${category.configPath} from backup")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to restore ${category.configPath}: ${t.message}")
        }
    }

    /** The installed Alpine release in `vMAJOR.MINOR` form, e.g. `v3.21`. */
    private fun alpineBranch(context: Context): String {
        val release = runCatching {
            File(RootfsManager.getInstance(context).rootfsDir, "etc/alpine-release").readText().trim()
        }.getOrNull().orEmpty()
        val parts = release.split('.')
        return if (parts.size >= 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty()) {
            "v${parts[0]}.${parts[1]}"
        } else {
            DEFAULT_ALPINE_BRANCH
        }
    }
}
