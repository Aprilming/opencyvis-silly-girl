package ai.sillygirl.update

import ai.sillygirl.network.HttpClientProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Checks GitHub Releases for newer versions of Silly Girl, downloads the
 * matching APK into `cacheDir/updates/`, and launches the system package
 * installer via [FileProvider].
 */
object AppUpdateManager {

    const val GITHUB_OWNER = "Aprilming"
    const val GITHUB_REPO = "opencyvis-silly-girl"
    const val GITHUB_REPO_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO"
    const val GITHUB_RELEASES_URL = "$GITHUB_REPO_URL/releases"
    const val GITHUB_LATEST_RELEASE_WEB_URL = "$GITHUB_RELEASES_URL/latest"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    const val RELEASES_LIST_API = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases?per_page=5"

    const val CONTACT_EMAIL = "7w0v0w7@gmail.com"
    const val HOMEPAGE_URL = "https://www.91kfc.vip/"

    private const val UPDATES_DIR = "updates"

    data class ReleaseAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
    )

    data class ReleaseInfo(
        val tagName: String,
        val name: String,
        val body: String,
        val htmlUrl: String,
        val publishedAt: String,
        val isPrerelease: Boolean,
        val assets: List<ReleaseAsset>,
    ) {
        val normalizedVersion: String
            get() = tagName.trim().removePrefix("v").removePrefix("V")
    }

    sealed class CheckResult {
        data class UpdateAvailable(
            val currentVersion: String,
            val release: ReleaseInfo,
            val apkAsset: ReleaseAsset?,
        ) : CheckResult()

        data class UpToDate(
            val currentVersion: String,
            val latestVersion: String,
        ) : CheckResult()

        data class NoReleases(
            val currentVersion: String,
        ) : CheckResult()

        data class Error(
            val message: String,
        ) : CheckResult()
    }

    private val apiClient: OkHttpClient by lazy {
        HttpClientProvider.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        HttpClientProvider.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun currentVersionName(context: Context): String = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName ?: "1.0"
    } catch (_: Exception) {
        "1.0"
    }

    fun currentVersionCode(context: Context): Long = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    } catch (_: Exception) {
        0L
    }

    fun isStandardFlavor(context: Context): Boolean =
        context.packageName.endsWith(".standard")

    suspend fun checkForUpdate(
        context: Context,
        apiUrl: String = LATEST_RELEASE_API,
        fallbackListUrl: String = RELEASES_LIST_API,
        client: OkHttpClient = apiClient,
    ): CheckResult = withContext(Dispatchers.IO) {
        val currentVersion = currentVersionName(context)
        val isStandard = isStandardFlavor(context)
        try {
            val latestRequest = Request.Builder()
                .url(apiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "SillyGirl-Android/$currentVersion")
                .build()

            val release: ReleaseInfo? = client.newCall(latestRequest).execute().use { resp ->
                when (resp.code) {
                    200 -> {
                        val body = resp.body?.string().orEmpty()
                        parseReleaseJson(JSONObject(body))
                    }
                    404 -> {
                        // Repo may have only pre-releases or no releases yet; check list endpoint.
                        fetchFirstNonDraftRelease(fallbackListUrl, currentVersion, client)
                    }
                    403, 429 -> {
                        // Shared proxy/VPN IPs frequently hit GitHub's 60 req/hr unauthenticated
                        // API rate limit. Fall back to GitHub web redirect + expanded_assets HTML.
                        fetchLatestReleaseViaWeb(currentVersion, client)
                    }
                    else -> {
                        throw IOException("HTTP ${resp.code}")
                    }
                }
            }

            if (release == null) {
                return@withContext CheckResult.NoReleases(currentVersion)
            }

            if (isNewerVersion(release.tagName, currentVersion)) {
                val asset = selectApkAsset(release.assets, isStandard)
                CheckResult.UpdateAvailable(
                    currentVersion = currentVersion,
                    release = release,
                    apkAsset = asset,
                )
            } else {
                CheckResult.UpToDate(
                    currentVersion = currentVersion,
                    latestVersion = release.normalizedVersion,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun fetchFirstNonDraftRelease(
        listUrl: String,
        currentVersion: String,
        client: OkHttpClient,
    ): ReleaseInfo? {
        val req = Request.Builder()
            .url(listUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "SillyGirl-Android/$currentVersion")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                if (resp.code == 404) return null
                if (resp.code == 403 || resp.code == 429) {
                    return fetchLatestReleaseViaWeb(currentVersion, client)
                }
                throw IOException("HTTP ${resp.code}")
            }
            val arr = JSONArray(resp.body?.string().orEmpty())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optBoolean("draft", false)) continue
                return parseReleaseJson(obj)
            }
            null
        }
    }

    /**
     * Fallback when `api.github.com` returns 403/429 (unauthenticated IP rate limit):
     * resolves the latest release tag via `github.com/.../releases/latest` 302 Location,
     * then parses APK assets from `releases/expanded_assets/<tag>` (with deterministic fallback).
     */
    private fun fetchLatestReleaseViaWeb(
        currentVersion: String,
        client: OkHttpClient,
        latestWebUrl: String = GITHUB_LATEST_RELEASE_WEB_URL,
    ): ReleaseInfo? {
        val noRedirectClient = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        val userAgent = "SillyGirl-Android/$currentVersion"
        var location: String? = null
        val headReq = Request.Builder()
            .url(latestWebUrl)
            .head()
            .header("User-Agent", userAgent)
            .build()
        noRedirectClient.newCall(headReq).execute().use { resp ->
            if (resp.code in 300..399) {
                location = resp.header("Location")
            } else if (resp.code == 405 || resp.code == 403) {
                // Retry with GET in case HEAD is blocked by an intermediary proxy.
                location = null
            } else if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
        }
        if (location.isNullOrBlank()) {
            val getReq = Request.Builder()
                .url(latestWebUrl)
                .get()
                .header("User-Agent", userAgent)
                .build()
            noRedirectClient.newCall(getReq).execute().use { resp ->
                if (resp.code in 300..399) {
                    location = resp.header("Location")
                } else if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}")
                }
            }
        }

        val tagName = extractTagFromLatestRedirect(location.orEmpty()) ?: return null
        val htmlUrl = "$GITHUB_RELEASES_URL/tag/$tagName"
        val expandedAssetsUrl = "$GITHUB_RELEASES_URL/expanded_assets/$tagName"

        val parsedAssets = runCatching {
            val assetsReq = Request.Builder()
                .url(expandedAssetsUrl)
                .get()
                .header("User-Agent", userAgent)
                .header("Accept", "text/html")
                .build()
            client.newCall(assetsReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    parseExpandedAssetsHtml(resp.body?.string().orEmpty())
                } else {
                    emptyList()
                }
            }
        }.getOrDefault(emptyList())

        val assets = parsedAssets.ifEmpty {
            listOf(
                ReleaseAsset(
                    name = "SillyGirl-$tagName-standard.apk",
                    downloadUrl = "$GITHUB_RELEASES_URL/download/$tagName/SillyGirl-$tagName-standard.apk",
                    sizeBytes = -1L,
                )
            )
        }

        return ReleaseInfo(
            tagName = tagName,
            name = tagName,
            body = "",
            htmlUrl = htmlUrl,
            publishedAt = "",
            isPrerelease = false,
            assets = assets,
        )
    }

    internal fun extractTagFromLatestRedirect(location: String): String? {
        val marker = "/releases/tag/"
        val idx = location.indexOf(marker)
        if (idx < 0) return null
        val rawTag = location.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .trimEnd('/')
            .trim()
        if (rawTag.isEmpty()) return null
        return runCatching { URLDecoder.decode(rawTag, "UTF-8") }.getOrDefault(rawTag)
    }

    internal fun parseExpandedAssetsHtml(html: String): List<ReleaseAsset> {
        if (html.isBlank()) return emptyList()
        val regex = Regex("""href="([^"]*/releases/download/[^"]+\.apk)"""", RegexOption.IGNORE_CASE)
        val seen = linkedSetOf<String>()
        val result = mutableListOf<ReleaseAsset>()
        for (match in regex.findAll(html)) {
            val href = match.groupValues[1].trim()
            if (href.isEmpty() || !seen.add(href)) continue
            val fullUrl = when {
                href.startsWith("http://") || href.startsWith("https://") -> href
                href.startsWith("/") -> "https://github.com$href"
                else -> "https://github.com/$href"
            }
            val rawName = href.substringAfterLast('/').substringBefore('?')
            val decodedName = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
            if (decodedName.isNotEmpty()) {
                result += ReleaseAsset(
                    name = decodedName,
                    downloadUrl = fullUrl,
                    sizeBytes = -1L,
                )
            }
        }
        return result
    }

    internal fun parseReleaseJson(obj: JSONObject): ReleaseInfo {
        val tagName = obj.optString("tag_name", "").trim()
        val name = obj.optString("name", "").trim().ifEmpty { tagName }
        val body = obj.optString("body", "").trim()
        val htmlUrl = obj.optString("html_url", GITHUB_RELEASES_URL).trim()
            .ifEmpty { GITHUB_RELEASES_URL }
        val publishedAt = obj.optString("published_at", "").trim()
        val isPrerelease = obj.optBoolean("prerelease", false)

        val assets = mutableListOf<ReleaseAsset>()
        val assetsArr = obj.optJSONArray("assets")
        if (assetsArr != null) {
            for (i in 0 until assetsArr.length()) {
                val item = assetsArr.optJSONObject(i) ?: continue
                val assetName = item.optString("name", "").trim()
                val downloadUrl = item.optString("browser_download_url", "").trim()
                val size = item.optLong("size", -1L)
                if (assetName.isNotEmpty() && downloadUrl.isNotEmpty()) {
                    assets += ReleaseAsset(assetName, downloadUrl, size)
                }
            }
        }
        return ReleaseInfo(
            tagName = tagName,
            name = name,
            body = body,
            htmlUrl = htmlUrl,
            publishedAt = publishedAt,
            isPrerelease = isPrerelease,
            assets = assets,
        )
    }

    /**
     * Picks the best matching APK asset for the currently running flavor.
     */
    internal fun selectApkAsset(
        assets: List<ReleaseAsset>,
        isStandardFlavor: Boolean,
    ): ReleaseAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        if (apks.isEmpty()) return null

        val lower = { a: ReleaseAsset -> a.name.lowercase() }
        return if (isStandardFlavor) {
            apks.firstOrNull { "standard" in lower(it) && "unsigned" !in lower(it) }
                ?: apks.firstOrNull { "standard" in lower(it) }
                ?: apks.firstOrNull { "unsigned" !in lower(it) && "system" !in lower(it) }
                ?: apks.first()
        } else {
            apks.firstOrNull { "system" in lower(it) && "unsigned" !in lower(it) }
                ?: apks.firstOrNull { "system" in lower(it) }
                ?: apks.firstOrNull { "unsigned" !in lower(it) }
                ?: apks.first()
        }
    }

    /**
     * Compares two SemVer-like version strings (with optional leading `v`/`V`,
     * optional `-prerelease`, and optional `+build`).
     * Returns true iff [remoteVersion] is strictly newer than [currentVersion].
     */
    internal fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
        val remote = parseVersion(remoteVersion)
        val current = parseVersion(currentVersion)

        val maxLen = maxOf(remote.core.size, current.core.size)
        for (i in 0 until maxLen) {
            val r = remote.core.getOrElse(i) { 0 }
            val c = current.core.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        // Core versions are equal: stable release > pre-release.
        if (remote.prerelease == null && current.prerelease != null) return true
        if (remote.prerelease != null && current.prerelease == null) return false
        if (remote.prerelease != null && current.prerelease != null) {
            return comparePrerelease(remote.prerelease, current.prerelease) > 0
        }
        return false
    }

    private data class ParsedVersion(
        val core: List<Int>,
        val prerelease: String?,
    )

    private fun parseVersion(raw: String): ParsedVersion {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('+')
        val dashIdx = cleaned.indexOf('-')
        val coreStr = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val pre = if (dashIdx >= 0) cleaned.substring(dashIdx + 1).ifBlank { null } else null
        val parts = coreStr.split('.').map { token ->
            token.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
        return ParsedVersion(parts, pre)
    }

    private fun comparePrerelease(a: String, b: String): Int {
        val aParts = a.split('.')
        val bParts = b.split('.')
        val maxLen = maxOf(aParts.size, bParts.size)
        for (i in 0 until maxLen) {
            if (i >= aParts.size) return -1
            if (i >= bParts.size) return 1
            val ap = aParts[i]
            val bp = bParts[i]
            val ai = ap.toIntOrNull()
            val bi = bp.toIntOrNull()
            val cmp = when {
                ai != null && bi != null -> ai.compareTo(bi)
                ai != null -> -1 // numeric identifiers have lower precedence than non-numeric
                bi != null -> 1
                else -> ap.compareTo(bp)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }

    /**
     * Downloads [asset] to `cacheDir/updates/<safeName>` with progress callbacks.
     * Cleans up stale files in the updates directory beforehand.
     */
    suspend fun downloadApk(
        context: Context,
        asset: ReleaseAsset,
        client: OkHttpClient = downloadClient,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, UPDATES_DIR).apply { mkdirs() }
        // Clean up previous update APKs to avoid wasting cache storage.
        dir.listFiles()?.forEach { it.delete() }

        val safeName = asset.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "sillygirl-update.apk" }
        val targetFile = File(dir, safeName)
        val tmpFile = File(dir, "$safeName.tmp")

        val request = Request.Builder()
            .url(asset.downloadUrl)
            .header("User-Agent", "SillyGirl-Android/${currentVersionName(context)}")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}")
                }
                val body = response.body ?: throw IOException("Empty response body")
                val total = body.contentLength().takeIf { it > 0 } ?: asset.sizeBytes

                body.byteStream().use { input ->
                    tmpFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        var lastReportAt = 0L
                        onProgress(0L, total)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportAt >= 120L || (total > 0 && downloaded >= total)) {
                                lastReportAt = now
                                onProgress(downloaded, total)
                            }
                        }
                        output.flush()
                        onProgress(downloaded, total)
                    }
                }
            }
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            targetFile
        } catch (e: Throwable) {
            tmpFile.delete()
            throw e
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun createUnknownSourcesSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    fun createInstallApkIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return ""
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }
}
