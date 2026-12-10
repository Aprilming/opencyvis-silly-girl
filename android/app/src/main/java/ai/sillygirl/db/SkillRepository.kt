package ai.sillygirl.db

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Installs, reads and manages skill packages.
 *
 * A skill is a folder containing `SKILL.md` (YAML frontmatter + Markdown body) and
 * optional scripts/assets. Skills are stored in
 * `filesDir/sillygirl-global/skills/<id>/`, which the sandbox exposes as
 * `/var/sillygirl/skills/<id>/`. The same bytes are visible to the host and to
 * the Alpine guest, so there is exactly one copy on disk.
 */
class SkillRepository(context: Context) {

    private val appContext = context.applicationContext
    private val dao = AppDatabase.getInstance(appContext).skillDao()
    private val bundledMutex = Mutex()

    private val httpClient = ai.sillygirl.network.HttpClientProvider.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    companion object {
        private const val TAG = "SkillRepository"
        const val GUEST_SKILLS_DIR = "/var/sillygirl/skills"
        private const val MAX_SKILLS_IN_PROMPT = 20
        private const val MAX_PROMPT_DESCRIPTION = 200
        private const val MAX_SKILL_BODY_CHARS = 24_000
        private const val MAX_FILE_BYTES = 4 * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 32 * 1024 * 1024
        private const val MAX_FILES = 200
        private const val GITHUB_API = "https://api.github.com"
        private const val GITHUB_RAW = "https://raw.githubusercontent.com"
        // jsDelivr mirrors public GitHub repos without the anonymous API rate
        // limit, which is only 60 requests/hour per IP.
        private const val JSDELIVR_DATA = "https://data.jsdelivr.com"
        private const val JSDELIVR_CDN = "https://cdn.jsdelivr.net"
        private const val SKILLHUB_API = "https://api.skillhub.cn"
        private const val SKILLHUB_SITE = "https://skillhub.cn"
        const val MINIS_SKILLS_OWNER = "OpenMinis"
        const val MINIS_SKILLS_REPO = "MinisSkills"

        fun skillsDir(context: Context): File =
            File(context.filesDir, "sillygirl-global/skills").apply { mkdirs() }

        /** Directory name for a skill name: lowercase ASCII, dashes for separators. */
        internal fun slugify(name: String): String {
            val slug = name.lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .take(60)
            return slug.ifBlank { "skill-" + Integer.toHexString(name.hashCode()) }
        }

        /**
         * Parses the SKILL.md frontmatter. Only `name`, `description` and `version`
         * are meaningful; the rest of the file is the instruction body.
         */
        internal fun parseSkillMd(content: String): ParsedSkill? {
            val trimmed = content.removePrefix("﻿").trimStart()
            if (!trimmed.startsWith("---")) return null
            val lines = trimmed.lines()
            var end = -1
            for (i in 1 until lines.size) {
                if (lines[i].trim() == "---") {
                    end = i
                    break
                }
            }
            if (end < 0) return null

            var name = ""
            var description = ""
            var version = "1.0.0"
            var i = 1
            while (i < end) {
                val line = lines[i]
                val colon = line.indexOf(':')
                if (colon < 0) {
                    i++
                    continue
                }
                val key = line.substring(0, colon).trim().lowercase()
                val raw = line.substring(colon + 1).trim()
                val isBlock = raw.startsWith("|") || raw.startsWith(">")
                val value: String
                if (isBlock && i + 1 < end) {
                    val fold = raw.startsWith(">")
                    val block = mutableListOf<String>()
                    var j = i + 1
                    while (j < end && (lines[j].isEmpty() || lines[j].first().isWhitespace())) {
                        block.add(lines[j].trim())
                        j++
                    }
                    value = if (fold) block.joinToString(" ").trim()
                    else block.joinToString("\n").trim('\n')
                    i = j
                } else {
                    value = raw
                    i++
                }
                when (key) {
                    "name" -> name = value
                    "description" -> description = value
                    "version" -> version = value
                }
            }
            if (name.isBlank()) return null
            val body = if (end + 1 < lines.size) {
                lines.subList(end + 1, lines.size).joinToString("\n").trim('\n')
            } else ""
            return ParsedSkill(name.trim(), description.trim(), version.trim().ifBlank { "1.0.0" }, body)
        }

        internal data class SkillHubRef(val namespace: String, val slug: String)

        /** Recognizes https://skillhub.cn/skills/{namespace}/{slug} and API homepage URLs. */
        internal fun parseSkillHubUrl(url: String): SkillHubRef? {
            return try {
                val uri = java.net.URI(url)
                val host = uri.host?.lowercase() ?: return null
                val segments = uri.path.trim('/').split('/').filter { it.isNotBlank() }
                when (host) {
                    "skillhub.cn", "www.skillhub.cn", "skillhub.tencent.com" -> {
                        if (segments.firstOrNull() != "skills") return null
                        if (segments.size >= 3) {
                            SkillHubRef(segments[1], segments[2])
                        } else if (segments.size == 2) {
                            queryParam(uri.rawQuery, "namespace")
                                ?.let { SkillHubRef(it, segments[1]) }
                        } else {
                            null
                        }
                    }
                    // An API skill homepage looks like https://api.skillhub.cn/{namespace}/{slug}.
                    "api.skillhub.cn" -> {
                        if (segments.size >= 2 && segments[0] != "api") {
                            SkillHubRef(segments[0], segments[1])
                        } else {
                            null
                        }
                    }
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun queryParam(rawQuery: String?, name: String): String? {
            if (rawQuery.isNullOrBlank()) return null
            for (pair in rawQuery.split('&')) {
                val separator = pair.indexOf('=')
                val key = if (separator < 0) pair else pair.substring(0, separator)
                if (key != name) continue
                val value = if (separator < 0) "" else pair.substring(separator + 1)
                return runCatching { java.net.URLDecoder.decode(value, "UTF-8") }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
            }
            return null
        }
    }

    data class ParsedSkill(
        val name: String,
        val description: String,
        val version: String,
        val body: String
    )

    sealed class ImportResult {
        data class Success(val skill: SkillEntity) : ImportResult()
        data class Failure(val message: String) : ImportResult()
    }

    data class CatalogEntry(val name: String, val url: String)

    sealed class CatalogResult {
        data class Success(val entries: List<CatalogEntry>) : CatalogResult()
        data class Failure(val message: String) : CatalogResult()
    }

    /** A skill published on SkillHub (https://skillhub.cn). */
    data class SkillHubEntry(
        val slug: String,
        val namespace: String,
        val name: String,
        val description: String,
        val version: String?
    )

    sealed class SkillHubCatalogResult {
        data class Success(val entries: List<SkillHubEntry>) : SkillHubCatalogResult()
        data class Failure(val message: String) : SkillHubCatalogResult()
    }

    // ── Queries ─────────────────────────────────────────────────────────

    /**
     * Installs or upgrades the skills bundled with the app.
     *
     * Bundled skills are always present, start enabled, and cannot be deleted.
     * If the user has disabled one, that choice survives future upgrades. The
     * folder is rewritten whenever the bundled version changes or the SKILL.md
     * has gone missing (for example after an external delete).
     */
    suspend fun ensureBundledSkills() = withContext(Dispatchers.IO) {
        bundledMutex.withLock {
            val now = System.currentTimeMillis()
            for (definition in BundledSkills.all) {
                val parsed = runCatching { parseSkillMd(definition.content) }.getOrNull()
                if (parsed == null) {
                    Log.w(TAG, "Bundled skill ${definition.id} has invalid frontmatter")
                    continue
                }
                val dir = File(skillsDir(appContext), definition.id)
                val skillMd = File(dir, "SKILL.md")
                val prev = dao.getById(definition.id)
                val upToDate = prev != null &&
                    prev.source == SkillEntity.SOURCE_BUNDLED &&
                    prev.version == definition.version &&
                    skillMd.isFile
                if (upToDate) continue

                if (!dir.exists() && !dir.mkdirs()) {
                    Log.w(TAG, "Could not create folder for bundled skill ${definition.id}")
                    continue
                }
                val written = runCatching {
                    skillMd.writeText(definition.content, Charsets.UTF_8)
                }.isSuccess
                if (!written) {
                    Log.w(TAG, "Could not write SKILL.md for bundled skill ${definition.id}")
                    continue
                }
                dao.upsert(
                    SkillEntity(
                        id = definition.id,
                        name = parsed.name,
                        description = parsed.description,
                        version = definition.version,
                        source = SkillEntity.SOURCE_BUNDLED,
                        sourceUrl = null,
                        enabled = prev?.enabled ?: true,
                        useCount = prev?.useCount ?: 0,
                        lastUsedAt = prev?.lastUsedAt,
                        createdAt = prev?.createdAt ?: now,
                        updatedAt = now
                    )
                )
                Log.i(
                    TAG,
                    "Installed bundled skill '${parsed.name}' " +
                        "(id=${definition.id}, v${definition.version})"
                )
            }
        }
    }

    /** True for skills shipped with the app; those are protected from deletion. */
    fun isBundled(skill: SkillEntity): Boolean =
        skill.source == SkillEntity.SOURCE_BUNDLED || BundledSkills.isBundledId(skill.id)

    /**
     * Reconciles the database with the skills directory: picks up folders added
     * outside the app, refreshes metadata from SKILL.md, and drops rows whose
     * folder has disappeared.
     */
    suspend fun refresh(): List<SkillEntity> = withContext(Dispatchers.IO) {
        ensureBundledSkills()
        val dir = skillsDir(appContext)
        val existing = dao.getAll().associateBy { it.id }
        val seen = mutableSetOf<String>()
        dir.listFiles()?.filter { it.isDirectory }?.forEach { folder ->
            val md = File(folder, "SKILL.md")
            if (!md.isFile) return@forEach
            val parsed = runCatching { parseSkillMd(md.readText()) }.getOrNull() ?: return@forEach
            val prev = existing[folder.name]
            val updatedAt = md.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
            val entity = SkillEntity(
                id = folder.name,
                name = parsed.name,
                description = parsed.description,
                version = parsed.version,
                source = prev?.source
                    ?: if (BundledSkills.isBundledId(folder.name)) {
                        SkillEntity.SOURCE_BUNDLED
                    } else {
                        SkillEntity.SOURCE_USER
                    },
                sourceUrl = prev?.sourceUrl,
                enabled = prev?.enabled ?: true,
                useCount = prev?.useCount ?: 0,
                lastUsedAt = prev?.lastUsedAt,
                createdAt = prev?.createdAt ?: updatedAt,
                updatedAt = updatedAt
            )
            if (prev == null || prev.name != entity.name ||
                prev.description != entity.description ||
                prev.version != entity.version ||
                prev.updatedAt != entity.updatedAt
            ) {
                dao.upsert(entity)
            }
            seen += folder.name
        }
        existing.keys.filter { it !in seen }.forEach { dao.delete(it) }
        dao.getAll()
    }

    suspend fun getAll(): List<SkillEntity> = withContext(Dispatchers.IO) {
        ensureBundledSkills()
        dao.getAll()
    }

    suspend fun getEnabled(): List<SkillEntity> = withContext(Dispatchers.IO) {
        ensureBundledSkills()
        dao.getEnabled()
    }

    suspend fun search(query: String): List<SkillEntity> = withContext(Dispatchers.IO) {
        if (query.isBlank()) dao.getAll() else dao.search(query.trim())
    }

    suspend fun setEnabled(skill: SkillEntity, enabled: Boolean) = withContext(Dispatchers.IO) {
        dao.setEnabled(skill.id, enabled, System.currentTimeMillis())
    }

    suspend fun setEnabledById(skillId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        dao.setEnabled(skillId, enabled, System.currentTimeMillis())
    }

    suspend fun recordUse(skill: SkillEntity) = withContext(Dispatchers.IO) {
        dao.incrementUse(skill.id, System.currentTimeMillis())
    }

    /**
     * Deletes a user-installed skill. Bundled skills are protected and return
     * `false` without touching their files or row.
     */
    suspend fun delete(skill: SkillEntity): Boolean = withContext(Dispatchers.IO) {
        if (isBundled(skill)) {
            Log.w(TAG, "Refusing to delete bundled skill ${skill.id}")
            return@withContext false
        }
        val dir = File(skillsDir(appContext), skill.id)
        if (dir.canonicalFile.parentFile == skillsDir(appContext).canonicalFile) {
            dir.deleteRecursively()
        }
        dao.delete(skill.id)
        true
    }

    /** Skills that should be advertised to the model, ordered by usefulness. */
    suspend fun getForPrompt(): List<SkillEntity> =
        getEnabled().take(MAX_SKILLS_IN_PROMPT)

    suspend fun findSkill(query: String): SkillEntity? = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext null
        dao.getById(slugify(q))?.let { return@withContext it }
        dao.getByName(q)?.let { return@withContext it }
        val all = dao.getAll()
        all.firstOrNull { it.id.equals(q, ignoreCase = true) || it.name.equals(q, ignoreCase = true) }
            ?: all.firstOrNull { it.name.contains(q, ignoreCase = true) }
    }

    /** Full SKILL.md body for the model. Falls back to the raw file if parsing fails. */
    suspend fun readSkillBody(skill: SkillEntity): String? = withContext(Dispatchers.IO) {
        val md = File(File(skillsDir(appContext), skill.id), "SKILL.md")
        if (!md.isFile) return@withContext null
        val raw = runCatching { md.readText() }.getOrNull() ?: return@withContext null
        val body = parseSkillMd(raw)?.body
        (body?.takeIf { it.isNotBlank() } ?: raw).take(MAX_SKILL_BODY_CHARS)
    }

    suspend fun readSkillFile(skill: SkillEntity): String? = withContext(Dispatchers.IO) {
        val md = File(File(skillsDir(appContext), skill.id), "SKILL.md")
        if (!md.isFile) null else runCatching { md.readText() }.getOrNull()
    }

    fun guestDir(skill: SkillEntity): String = "$GUEST_SKILLS_DIR/${skill.id}"

    // ── Import: text / zip / URL ────────────────────────────────────────

    suspend fun importText(
        content: String,
        source: String = SkillEntity.SOURCE_USER,
        sourceUrl: String? = null
    ): ImportResult = withContext(Dispatchers.IO) {
        val parsed = parseSkillMd(content)
            ?: return@withContext ImportResult.Failure("SKILL.md is missing a valid YAML frontmatter with a name.")
        install(
            parsed = parsed,
            files = mapOf("SKILL.md" to content.toByteArray(Charsets.UTF_8)),
            source = source,
            sourceUrl = sourceUrl
        )
    }

    suspend fun importZip(
        bytes: ByteArray,
        source: String = SkillEntity.SOURCE_USER,
        sourceUrl: String? = null
    ): ImportResult = withContext(Dispatchers.IO) {
        val files = readZipEntries(bytes)
            ?: return@withContext ImportResult.Failure("The archive does not contain a SKILL.md.")
        val skillMd = files.keys
            .filter { it.equals("SKILL.md", ignoreCase = true) || it.endsWith("/SKILL.md", ignoreCase = true) }
            .minByOrNull { it.count { c -> c == '/' } }
            ?: return@withContext ImportResult.Failure("The archive does not contain a SKILL.md.")
        val prefix = if (skillMd.contains('/')) skillMd.substringBeforeLast('/') + "/" else ""
        val relative = files.mapNotNull { (path, data) ->
            if (!path.startsWith(prefix, ignoreCase = true)) return@mapNotNull null
            val rel = path.removePrefix(prefix)
            if (rel.isBlank() || isUnsafeRelativePath(rel)) null else rel to data
        }.toMap()
        val content = relative.entries
            .firstOrNull { it.key.equals("SKILL.md", ignoreCase = true) }
            ?.value
            ?.toString(Charsets.UTF_8)
            ?: return@withContext ImportResult.Failure("Could not read SKILL.md from the archive.")
        val parsed = parseSkillMd(content)
            ?: return@withContext ImportResult.Failure("SKILL.md is missing a valid YAML frontmatter with a name.")
        install(parsed, relative, source, sourceUrl)
    }

    suspend fun importFromUrl(url: String): ImportResult = withContext(Dispatchers.IO) {
        val cleaned = url.trim()
        if (!cleaned.startsWith("https://", ignoreCase = true)) {
            return@withContext ImportResult.Failure("Only HTTPS URLs are supported.")
        }
        try {
            val github = parseGithubUrl(cleaned)
            if (github != null) {
                if (github.path.endsWith("SKILL.md", ignoreCase = true)) {
                    val text = fetchText(rawFileUrl(github))
                        ?: return@withContext ImportResult.Failure("Could not download SKILL.md.")
                    return@withContext importText(text, SkillEntity.SOURCE_GITHUB, cleaned)
                }
                val files = fetchGithubDirectory(github)
                if (files.isEmpty()) {
                    return@withContext ImportResult.Failure("No files found at that GitHub location.")
                }
                val skillMd = files.keys.minByOrNull { it.count { c -> c == '/' } }
                    ?.takeIf { it.endsWith("SKILL.md", ignoreCase = true) }
                    ?: return@withContext ImportResult.Failure("The folder does not contain a SKILL.md.")
                val prefix = if (skillMd.contains('/')) skillMd.substringBeforeLast('/') + "/" else ""
                val relative = files.mapNotNull { (path, data) ->
                    if (!path.startsWith(prefix)) return@mapNotNull null
                    val rel = path.removePrefix(prefix)
                    if (rel.isBlank() || isUnsafeRelativePath(rel)) null else rel to data
                }.toMap()
                val content = relative.entries
                    .firstOrNull { it.key.equals("SKILL.md", ignoreCase = true) }
                    ?.value
                    ?.toString(Charsets.UTF_8)
                    ?: return@withContext ImportResult.Failure("Could not read SKILL.md.")
                val parsed = parseSkillMd(content)
                    ?: return@withContext ImportResult.Failure("SKILL.md is missing a valid YAML frontmatter with a name.")
                return@withContext install(parsed, relative, SkillEntity.SOURCE_GITHUB, cleaned)
            }
            val skillHub = parseSkillHubUrl(cleaned)
            if (skillHub != null) {
                return@withContext installFromSkillHub(skillHub.namespace, skillHub.slug)
            }
            val text = fetchText(cleaned)
                ?: return@withContext ImportResult.Failure("Could not download the file.")
            importText(text, SkillEntity.SOURCE_USER, cleaned)
        } catch (e: Exception) {
            Log.w(TAG, "URL import failed: ${e.message}")
            ImportResult.Failure(e.message ?: "Download failed.")
        }
    }

    /**
     * Lists the skills in OpenMinis/MinisSkills.
     *
     * jsDelivr is tried first: it mirrors public GitHub repositories without the
     * 60 requests/hour anonymous GitHub API limit. The GitHub tree API remains a
     * fallback.
     */
    suspend fun listMinisSkills(): CatalogResult = withContext(Dispatchers.IO) {
        for (branch in listOf("main", "master")) {
            val listing = fetchJsdelivrFiles(MINIS_SKILLS_OWNER, MINIS_SKILLS_REPO, branch)
            if (listing != null) {
                val result = catalogFromPaths(listing, branch)
                if (result is CatalogResult.Success) return@withContext result
            }
        }
        for (branch in listOf("main", "master")) {
            val tree = fetchGithubTree(MINIS_SKILLS_OWNER, MINIS_SKILLS_REPO, branch)
            if (tree != null) {
                val paths = mutableListOf<String>()
                for (i in 0 until tree.length()) {
                    val item = tree.optJSONObject(i) ?: continue
                    if (item.optString("type") != "blob") continue
                    paths += item.optString("path")
                }
                val result = catalogFromPaths(paths, branch)
                if (result is CatalogResult.Success) return@withContext result
            }
        }
        CatalogResult.Failure("Could not reach GitHub. Check the network connection or try again later.")
    }

    private fun catalogFromPaths(paths: List<String>, branch: String): CatalogResult {
        val entries = paths
            .filter { it.endsWith("/SKILL.md", ignoreCase = true) }
            .mapNotNull { path ->
                val dir = path.substringBeforeLast('/')
                val name = dir.substringAfterLast('/')
                if (name.isBlank()) null
                else CatalogEntry(
                    name = name,
                    url = "https://github.com/$MINIS_SKILLS_OWNER/$MINIS_SKILLS_REPO/tree/$branch/$dir"
                )
            }
            .distinctBy { it.url }
            .sortedBy { it.name.lowercase() }
        return if (entries.isEmpty()) {
            CatalogResult.Failure("No skills found in $MINIS_SKILLS_OWNER/$MINIS_SKILLS_REPO.")
        } else {
            CatalogResult.Success(entries)
        }
    }

    // ── SkillHub catalog ────────────────────────────────────────────────

    /**
     * Lists popular skills from SkillHub (https://skillhub.cn).
     *
     * SkillHub's public catalog API returns display metadata; the actual package
     * is a zip downloaded through `/api/v1/download`.
     */
    suspend fun listSkillHubSkills(limit: Int = 50): SkillHubCatalogResult =
        withContext(Dispatchers.IO) {
            val pageSize = limit.coerceIn(1, 100)
            val url = "$SKILLHUB_API/api/skills?page=1&pageSize=$pageSize" +
                    "&sortBy=downloads&order=desc"
            val body = fetchText(url)
                ?: return@withContext SkillHubCatalogResult.Failure("Could not reach SkillHub.")
            val root = runCatching { JSONObject(body) }.getOrNull()
                ?: return@withContext SkillHubCatalogResult.Failure(
                    "Unexpected response from SkillHub."
                )
            if (root.optInt("code", -1) != 0) {
                val message = root.optString("message").ifBlank { "SkillHub returned an error." }
                return@withContext SkillHubCatalogResult.Failure(message)
            }
            val skills = root.optJSONObject("data")?.optJSONArray("skills") ?: JSONArray()
            val entries = mutableListOf<SkillHubEntry>()
            for (i in 0 until skills.length()) {
                val item = skills.optJSONObject(i) ?: continue
                val slug = item.optString("slug").trim()
                val namespace = item.optJSONObject("namespace")
                    ?.optString("handle")
                    ?.trim()
                    .orEmpty()
                if (slug.isEmpty() || namespace.isEmpty()) continue
                entries += SkillHubEntry(
                    slug = slug,
                    namespace = namespace,
                    name = item.optString("name").trim().ifBlank { slug },
                    description = item.optString("description_zh")
                        .ifBlank { item.optString("description") }
                        .trim(),
                    version = item.optString("version").trim().takeIf { it.isNotEmpty() }
                )
            }
            if (entries.isEmpty()) {
                SkillHubCatalogResult.Failure("No skills found on SkillHub.")
            } else {
                SkillHubCatalogResult.Success(entries)
            }
        }

    /** Downloads a SkillHub skill package (zip) and installs it. */
    suspend fun installFromSkillHub(
        namespace: String,
        slug: String,
        version: String? = null
    ): ImportResult = withContext(Dispatchers.IO) {
        val url = buildString {
            append(SKILLHUB_API).append("/api/v1/download?slug=")
            append(URLEncoder.encode(slug, "UTF-8"))
            append("&namespace=").append(URLEncoder.encode(namespace, "UTF-8"))
            if (!version.isNullOrBlank()) {
                append("&version=").append(URLEncoder.encode(version, "UTF-8"))
            }
        }
        val bytes = fetchBytes(url)
            ?: return@withContext ImportResult.Failure("Could not download the skill from SkillHub.")
        if (!looksLikeZip(bytes)) {
            return@withContext ImportResult.Failure(
                "SkillHub did not return a valid skill archive."
            )
        }
        importZip(bytes, SkillEntity.SOURCE_SKILLHUB, skillHubPageUrl(namespace, slug))
    }

    private fun skillHubPageUrl(namespace: String, slug: String): String =
        "$SKILLHUB_SITE/skills/${encodePath(namespace)}/${encodePath(slug)}"

    // ── Installation internals ──────────────────────────────────────────

    private fun install(
        parsed: ParsedSkill,
        files: Map<String, ByteArray>,
        source: String,
        sourceUrl: String?
    ): ImportResult {
        val id = uniqueId(parsed.name)
        val base = skillsDir(appContext)
        val dir = File(base, id)
        try {
            if (dir.exists()) dir.deleteRecursively()
            if (!dir.mkdirs()) return ImportResult.Failure("Could not create the skill directory.")
            var total = 0
            for ((relative, data) in files) {
                if (isUnsafeRelativePath(relative)) continue
                total += data.size
                if (total > MAX_TOTAL_BYTES) {
                    dir.deleteRecursively()
                    return ImportResult.Failure(
                        "The skill is too large (limit ${MAX_TOTAL_BYTES / 1024 / 1024} MB)."
                    )
                }
                val target = File(dir, relative)
                val canonicalDir = dir.canonicalPath + File.separator
                if (!target.canonicalPath.startsWith(canonicalDir)) continue
                target.parentFile?.mkdirs()
                target.writeBytes(data)
            }
            val now = System.currentTimeMillis()
            val prev = dao.getById(id)
            val entity = SkillEntity(
                id = id,
                name = parsed.name,
                description = parsed.description,
                version = parsed.version,
                source = source,
                sourceUrl = sourceUrl,
                enabled = prev?.enabled ?: true,
                useCount = prev?.useCount ?: 0,
                lastUsedAt = prev?.lastUsedAt,
                createdAt = prev?.createdAt ?: now,
                updatedAt = now
            )
            dao.upsert(entity)
            Log.i(TAG, "Installed skill '${parsed.name}' (id=$id, files=${files.size}, source=$source)")
            return ImportResult.Success(entity)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to install skill '${parsed.name}'", e)
            runCatching { dir.deleteRecursively() }
            return ImportResult.Failure(e.message ?: "Could not install the skill.")
        }
    }

    private fun uniqueId(name: String): String {
        val base = slugify(name)
        // Ids used by bundled skills are reserved. A user import that happens to
        // share a name gets its own folder instead of overwriting the built-in.
        if (BundledSkills.isBundledId(base)) {
            var candidate = "$base-custom"
            var suffix = 2
            while (dao.getById(candidate) != null) {
                candidate = "$base-custom-$suffix"
                suffix++
            }
            return candidate
        }
        var candidate = base
        var suffix = 2
        while (true) {
            val existing = dao.getById(candidate)
            if (existing == null || existing.name.equals(name, ignoreCase = true)) return candidate
            candidate = "$base-$suffix"
            suffix++
        }
    }

    private fun readZipEntries(bytes: ByteArray): Map<String, ByteArray>? {
        val result = linkedMapOf<String, ByteArray>()
        var total = 0
        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name.replace('\\', '/').removePrefix("./")
                if (!entry.isDirectory && !isUnsafeRelativePath(name)) {
                    val data = zip.readLimited(MAX_FILE_BYTES) ?: return null
                    total += data.size
                    if (total > MAX_TOTAL_BYTES) return null
                    result[name] = data
                    if (result.size > MAX_FILES) return null
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return result.ifEmpty { null }
    }

    private fun ZipInputStream.readLimited(limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun looksLikeZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

    private fun isUnsafeRelativePath(path: String): Boolean {
        if (path.isBlank()) return true
        val normalized = path.replace('\\', '/')
        if (normalized.startsWith("/")) return true
        val parts = normalized.split('/')
        if (parts.any { it == ".." || it.isBlank() }) return true
        return parts.any { it.startsWith(".") && it != "." }
    }

    // ── GitHub / SkillHub URL helpers ───────────────────────────────────

    private data class GithubRef(
        val owner: String,
        val repo: String,
        val branch: String,
        val path: String
    )

    private fun parseGithubUrl(url: String): GithubRef? {
        return try {
            val uri = java.net.URI(url)
            val host = uri.host?.lowercase() ?: return null
            val segments = uri.path.trim('/').split('/').filter { it.isNotBlank() }
            when (host) {
                "raw.githubusercontent.com" -> {
                    if (segments.size < 4) return null
                    GithubRef(segments[0], segments[1], segments[2], segments.drop(3).joinToString("/"))
                }
                "github.com" -> {
                    if (segments.size < 2) return null
                    val owner = segments[0]
                    val repo = segments[1].removeSuffix(".git")
                    if (segments.size == 2) {
                        GithubRef(owner, repo, "main", "")
                    } else if (segments[2] == "blob" || segments[2] == "tree") {
                        if (segments.size < 4) return null
                        GithubRef(owner, repo, segments[3], segments.drop(4).joinToString("/"))
                    } else {
                        null
                    }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun rawFileUrl(ref: GithubRef): String =
        "$GITHUB_RAW/${ref.owner}/${ref.repo}/${ref.branch}/${encodePath(ref.path)}"

    private fun fetchGithubDirectory(ref: GithubRef): Map<String, ByteArray> {
        val prefix = ref.path.trim('/').let { if (it.isEmpty()) "" else "$it/" }

        // jsDelivr first: no anonymous API rate limit.
        val jsdelivr = fetchJsdelivrFiles(ref.owner, ref.repo, ref.branch)
        if (jsdelivr != null) {
            val files = downloadPaths(jsdelivr, prefix) { path ->
                "$JSDELIVR_CDN/gh/${ref.owner}/${ref.repo}@${ref.branch}/${encodePath(path)}"
            }
            if (files.isNotEmpty()) return files
        }

        // Fallback: one recursive tree request, then raw downloads.
        val tree = fetchGithubTree(ref.owner, ref.repo, ref.branch)
        if (tree != null) {
            val paths = mutableListOf<String>()
            for (i in 0 until tree.length()) {
                val item = tree.optJSONObject(i) ?: continue
                if (item.optString("type") == "blob") paths += item.optString("path")
            }
            val files = downloadPaths(paths, prefix) { path ->
                "$GITHUB_RAW/${ref.owner}/${ref.repo}/${ref.branch}/${encodePath(path)}"
            }
            if (files.isNotEmpty()) return files
        }
        return fetchGithubDirectoryViaContents(ref, ref.path, 0)
    }

    private fun downloadPaths(
        paths: List<String>,
        prefix: String,
        urlFor: (String) -> String
    ): Map<String, ByteArray> {
        val files = linkedMapOf<String, ByteArray>()
        var total = 0
        for (path in paths) {
            if (!path.startsWith(prefix, ignoreCase = true)) continue
            val rel = path.removePrefix(prefix)
            if (rel.isBlank() || isUnsafeRelativePath(rel)) continue
            if (files.size >= MAX_FILES) break
            val data = runCatching { fetchBytes(urlFor(path)) }.getOrNull() ?: continue
            if (data.size > MAX_FILE_BYTES) continue
            total += data.size
            if (total > MAX_TOTAL_BYTES) break
            files[rel] = data
        }
        return files
    }

    private fun fetchJsdelivrFiles(owner: String, repo: String, branch: String): List<String>? {
        val url = "$JSDELIVR_DATA/v1/packages/gh/$owner/$repo@" +
                "${URLEncoder.encode(branch, "UTF-8")}?structure=flat"
        val body = fetchText(url) ?: return null
        val files = runCatching { JSONObject(body).optJSONArray("files") }.getOrNull() ?: return null
        val result = mutableListOf<String>()
        for (i in 0 until files.length()) {
            val name = files.optJSONObject(i)?.optString("name").orEmpty()
            if (name.isNotBlank()) result += name.trimStart('/')
        }
        return result
    }

    private fun fetchGithubDirectoryViaContents(
        ref: GithubRef,
        path: String,
        depth: Int
    ): Map<String, ByteArray> {
        if (depth > 3) return emptyMap()
        val url = "$GITHUB_API/repos/${ref.owner}/${ref.repo}/contents/${encodePath(path)}" +
                "?ref=${URLEncoder.encode(ref.branch, "UTF-8")}"
        val body = fetchText(url) ?: return emptyMap()
        val root = runCatching { JSONArray(body) }.getOrNull() ?: return emptyMap()
        val files = linkedMapOf<String, ByteArray>()
        var total = 0
        for (i in 0 until root.length()) {
            val item = root.optJSONObject(i) ?: continue
            val itemPath = item.optString("path")
            val rel = itemPath.removePrefix(ref.path.trim('/')).trimStart('/')
            when (item.optString("type")) {
                "file" -> {
                    if (rel.isBlank() || isUnsafeRelativePath(rel) || files.size >= MAX_FILES) continue
                    val data = runCatching {
                        fetchBytes("$GITHUB_RAW/${ref.owner}/${ref.repo}/${ref.branch}/${encodePath(itemPath)}")
                    }.getOrNull() ?: continue
                    if (data.size > MAX_FILE_BYTES) continue
                    total += data.size
                    if (total > MAX_TOTAL_BYTES) break
                    files[rel] = data
                }
                "dir" -> {
                    val nested = fetchGithubDirectoryViaContents(ref, itemPath, depth + 1)
                    for ((k, v) in nested) {
                        if (files.size >= MAX_FILES) break
                        files[k] = v
                    }
                }
            }
        }
        return files
    }

    private fun fetchGithubTree(owner: String, repo: String, branch: String): JSONArray? {
        val url = "$GITHUB_API/repos/$owner/$repo/git/trees/" +
                "${URLEncoder.encode(branch, "UTF-8")}?recursive=1"
        val body = fetchText(url, accept = "application/vnd.github+json") ?: return null
        return runCatching { JSONObject(body).optJSONArray("tree") }.getOrNull()
    }

    private fun fetchText(url: String, accept: String? = null): String? {
        val response = try {
            val builder = Request.Builder().url(url).header("User-Agent", "Silly Girl")
            if (accept != null) builder.header("Accept", accept)
            httpClient.newCall(builder.build()).execute()
        } catch (e: Exception) {
            Log.w(TAG, "GET failed: $url (${e.message})")
            return null
        }
        response.use {
            if (!it.isSuccessful) {
                Log.w(TAG, "GET $url -> HTTP ${it.code}")
                return null
            }
            return it.body?.string()
        }
    }

    private fun fetchBytes(url: String): ByteArray? {
        val response = try {
            httpClient.newCall(
                Request.Builder().url(url).header("User-Agent", "Silly Girl").build()
            ).execute()
        } catch (e: Exception) {
            Log.w(TAG, "GET bytes failed: $url (${e.message})")
            return null
        }
        response.use {
            if (!it.isSuccessful) return null
            return it.body?.bytes()
        }
    }

    private fun encodePath(path: String): String =
        path.split('/').joinToString("/") {
            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
}
