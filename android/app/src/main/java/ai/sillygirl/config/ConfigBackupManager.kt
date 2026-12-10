package ai.sillygirl.config

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import ai.sillygirl.AppIconManager
import ai.sillygirl.db.AppDatabase
import ai.sillygirl.db.GlobalMemoryEntity
import ai.sillygirl.db.RoutineEntity
import ai.sillygirl.soul.SoulIcon
import ai.sillygirl.soul.SoulStore
import ai.sillygirl.update.AppUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Full configuration backup & restore for seamless device migration.
 *
 * Exports and restores:
 * - All configuration SharedPreferences (main settings, AI profiles, sub-agents,
 *   IM channels, Web Remote & FRP, notification forwarding, security/blacklist,
 *   appearance/icon, ACP servers, browser settings, sandbox mirrors/DNS/mounts)
 * - File-backed configs (MCP servers, browser bookmarks, active SOUL.md & Soul library)
 * - Room DB user configs (Global Memories & Routines/Schedules)
 *
 * Device-bound wireless ADB pairing keys (`adb_key`, `adb_connection`,
 * `setup_progress`) are intentionally excluded because ADB pairing is tied
 * to each physical device's wireless debugging daemon.
 */
object ConfigBackupManager {

    const val BACKUP_FORMAT = "sillygirl_config_backup"
    const val BACKUP_VERSION = 1

    /**
     * All SharedPreferences files included in full migration backups.
     */
    val BACKUP_PREFS_NAMES = listOf(
        ConfigRepository.PREFS_NAME, // "sillygirl_config": AI, IM, Web Remote, FRP, Security, SubAgents, UI, etc.
        "sillygirl_profiles",        // Saved AI provider profiles
        "sillygirl_acp_servers",     // Remote ACP server configs
        "browser_settings",          // Built-in browser preferences
        "mirror_settings",           // Linux sandbox apt/apk/pip/npm mirrors
        "container_network",         // Linux sandbox DNS config
        "sillygirl_external_mounts", // External mounted folder entries
    )

    private const val FILE_MCP_SERVERS = "alpine-rootfs/var/sillygirl/mcp-servers/servers.json"
    private const val FILE_BROWSER_BOOKMARKS = "browser_bookmarks.json"
    private const val FILE_SOUL_MD = "sillygirl-global/memory/SOUL.md"
    private const val FILE_SOUL_ICON = "sillygirl-global/memory/${SoulIcon.SIDECAR_NAME}"
    private const val DIR_SOUL_LIBRARY = "sillygirl-global/memory/souls"

    data class BackupSummary(
        val formatVersion: Int,
        val exportedAt: Long,
        val appVersion: String,
        val prefFilesCount: Int,
        val totalPrefKeys: Int,
        val aiProfilesCount: Int,
        val acpServersCount: Int,
        val mcpServersCount: Int,
        val hasSoul: Boolean,
        val soulLibraryFilesCount: Int,
        val memoriesCount: Int,
        val routinesCount: Int,
        val bookmarksCount: Int,
    )

    /**
     * Exports all portable configuration into a pretty-printed JSON string.
     */
    suspend fun exportToJson(
        context: Context,
        includeDatabase: Boolean = true,
    ): String = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val root = JSONObject().apply {
            put("format", BACKUP_FORMAT)
            put("version", BACKUP_VERSION)
            put("exportedAt", System.currentTimeMillis())
            put("appVersion", AppUpdateManager.currentVersionName(appContext))
        }

        // 1. SharedPreferences
        val prefsObj = JSONObject()
        for (name in BACKUP_PREFS_NAMES) {
            val prefs = appContext.getSharedPreferences(name, Context.MODE_PRIVATE)
            val serialized = serializeSharedPreferences(prefs)
            if (serialized.length() > 0) {
                prefsObj.put(name, serialized)
            }
        }
        root.put("sharedPreferences", prefsObj)

        // 2. File-backed configs
        val filesObj = JSONObject()
        readTextFileIfPresent(File(appContext.filesDir, FILE_MCP_SERVERS))?.let {
            filesObj.put("mcp_servers", it)
        }
        readTextFileIfPresent(File(appContext.filesDir, FILE_BROWSER_BOOKMARKS))?.let {
            filesObj.put("browser_bookmarks", it)
        }
        readTextFileIfPresent(File(appContext.filesDir, FILE_SOUL_MD))?.let {
            filesObj.put("soul_md", it)
        }
        readTextFileIfPresent(File(appContext.filesDir, FILE_SOUL_ICON))?.let {
            filesObj.put("soul_icon", it)
        }
        val soulsDir = File(appContext.filesDir, DIR_SOUL_LIBRARY)
        if (soulsDir.isDirectory) {
            val libObj = JSONObject()
            soulsDir.listFiles()
                ?.filter { it.isFile && isSafeFileName(it.name) }
                ?.sortedBy { it.name }
                ?.forEach { file ->
                    readTextFileIfPresent(file)?.let { content ->
                        libObj.put(file.name, content)
                    }
                }
            if (libObj.length() > 0) {
                filesObj.put("soul_library", libObj)
            }
        }
        root.put("files", filesObj)

        // 3. Room DB (Memories & Routines)
        if (includeDatabase) {
            try {
                val db = AppDatabase.getInstance(appContext)
                val memories = db.globalMemoryDao().getAll()
                val memoriesArr = JSONArray()
                for (m in memories) {
                    memoriesArr.put(serializeMemory(m))
                }
                root.put("memories", memoriesArr)

                val routines = db.routineDao().getAllRoutines()
                val routinesArr = JSONArray()
                for (r in routines) {
                    routinesArr.put(serializeRoutine(r))
                }
                root.put("routines", routinesArr)
            } catch (_: Exception) {
                // Keep export resilient even if DB is unavailable in isolated unit tests.
            }
        }

        root.toString(2)
    }

    /**
     * Parses and validates a backup JSON string and returns a human-readable summary
     * without mutating any local state.
     */
    fun inspectBackup(jsonString: String): Result<BackupSummary> = runCatching {
        val root = JSONObject(jsonString)
        val format = root.optString("format", "")
        require(format == BACKUP_FORMAT) { "Not a valid Silly Girl configuration backup" }
        val version = root.optInt("version", 0)
        require(version in 1..BACKUP_VERSION) { "Unsupported backup version: $version" }

        val prefsObj = root.optJSONObject("sharedPreferences") ?: JSONObject()
        var totalKeys = 0
        val prefNames = prefsObj.keys()
        while (prefNames.hasNext()) {
            val name = prefNames.next()
            totalKeys += prefsObj.optJSONObject(name)?.length() ?: 0
        }

        val aiProfilesCount = countJsonArrayInPref(prefsObj, "sillygirl_profiles", "profiles_json")
        val acpServersCount = countJsonArrayInPref(prefsObj, "sillygirl_acp_servers", "servers_json")

        val filesObj = root.optJSONObject("files") ?: JSONObject()
        val mcpServersCount = countMcpServers(filesObj.optString("mcp_servers", ""))
        val bookmarksCount = countJsonArrayText(filesObj.optString("browser_bookmarks", ""))
        val hasSoul = filesObj.has("soul_md") && filesObj.optString("soul_md", "").isNotBlank()
        val soulLibCount = filesObj.optJSONObject("soul_library")?.length() ?: 0
        val memoriesCount = root.optJSONArray("memories")?.length() ?: 0
        val routinesCount = root.optJSONArray("routines")?.length() ?: 0

        BackupSummary(
            formatVersion = version,
            exportedAt = root.optLong("exportedAt", 0L),
            appVersion = root.optString("appVersion", ""),
            prefFilesCount = prefsObj.length(),
            totalPrefKeys = totalKeys,
            aiProfilesCount = aiProfilesCount,
            acpServersCount = acpServersCount,
            mcpServersCount = mcpServersCount,
            hasSoul = hasSoul,
            soulLibraryFilesCount = soulLibCount,
            memoriesCount = memoriesCount,
            routinesCount = routinesCount,
            bookmarksCount = bookmarksCount,
        )
    }

    /**
     * Restores all settings, files, memories, and routines from [jsonString].
     */
    suspend fun importFromJson(
        context: Context,
        jsonString: String,
        includeDatabase: Boolean = true,
        applyRuntimeEffects: Boolean = true,
    ): Result<BackupSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val summary = inspectBackup(jsonString).getOrThrow()
            val root = JSONObject(jsonString)
            val appContext = context.applicationContext

            // 1. Restore SharedPreferences (only whitelisted pref files)
            val prefsObj = root.optJSONObject("sharedPreferences")
            if (prefsObj != null) {
                for (name in BACKUP_PREFS_NAMES) {
                    val entries = prefsObj.optJSONObject(name) ?: continue
                    val prefs = appContext.getSharedPreferences(name, Context.MODE_PRIVATE)
                    restoreSharedPreferences(prefs, entries)
                }
            }

            // 2. Restore file-backed configs
            val filesObj = root.optJSONObject("files")
            if (filesObj != null) {
                if (filesObj.has("mcp_servers")) {
                    writeTextFile(
                        File(appContext.filesDir, FILE_MCP_SERVERS),
                        filesObj.optString("mcp_servers", ""),
                    )
                }
                if (filesObj.has("browser_bookmarks")) {
                    writeTextFile(
                        File(appContext.filesDir, FILE_BROWSER_BOOKMARKS),
                        filesObj.optString("browser_bookmarks", ""),
                    )
                }
                if (filesObj.has("soul_md")) {
                    writeTextFile(
                        File(appContext.filesDir, FILE_SOUL_MD),
                        filesObj.optString("soul_md", ""),
                    )
                }
                if (filesObj.has("soul_icon")) {
                    writeTextFile(
                        File(appContext.filesDir, FILE_SOUL_ICON),
                        filesObj.optString("soul_icon", ""),
                    )
                }
                val libObj = filesObj.optJSONObject("soul_library")
                if (libObj != null) {
                    val soulsDir = File(appContext.filesDir, DIR_SOUL_LIBRARY).apply { mkdirs() }
                    val keys = libObj.keys()
                    while (keys.hasNext()) {
                        val fileName = keys.next()
                        if (!isSafeFileName(fileName)) continue
                        writeTextFile(File(soulsDir, fileName), libObj.optString(fileName, ""))
                    }
                }
                if (applyRuntimeEffects) {
                    runCatching { SoulStore.refreshCache(appContext) }
                }
            }

            // 3. Restore Room DB (Memories & Routines)
            if (includeDatabase) {
                val db = AppDatabase.getInstance(appContext)

                val memoriesArr = root.optJSONArray("memories")
                if (memoriesArr != null) {
                    val dao = db.globalMemoryDao()
                    for (i in 0 until memoriesArr.length()) {
                        val item = memoriesArr.optJSONObject(i) ?: continue
                        val entity = deserializeMemory(item) ?: continue
                        val existing = dao.getByKey(entity.key)
                        if (existing != null) {
                            dao.update(entity.copy(id = existing.id))
                        } else {
                            dao.insert(entity)
                        }
                    }
                }

                val routinesArr = root.optJSONArray("routines")
                if (routinesArr != null) {
                    val dao = db.routineDao()
                    val existingByIdentity = dao.getAllRoutines()
                        .associateBy { "${it.category}|${it.name}" }
                    for (i in 0 until routinesArr.length()) {
                        val item = routinesArr.optJSONObject(i) ?: continue
                        val entity = deserializeRoutine(item) ?: continue
                        val existing = existingByIdentity["${entity.category}|${entity.name}"]
                        if (existing != null) {
                            dao.updateRoutine(entity.copy(id = existing.id))
                        } else {
                            dao.insertRoutine(entity)
                        }
                    }
                }
            }

            // 4. Sync immediate runtime effects (theme, launcher icon)
            if (applyRuntimeEffects) {
                runCatching { AppIconManager.sync(appContext) }
                val themeMode = ConfigRepository(appContext).themeMode
                withContext(Dispatchers.Main) {
                    applyThemeMode(themeMode)
                }
            }

            summary
        }
    }

    internal fun serializeSharedPreferences(prefs: SharedPreferences): JSONObject {
        val out = JSONObject()
        val all = prefs.all
        for ((key, value) in all) {
            if (value == null) continue
            val entry = JSONObject()
            when (value) {
                is String -> {
                    entry.put("type", "string")
                    entry.put("value", value)
                }
                is Boolean -> {
                    entry.put("type", "boolean")
                    entry.put("value", value)
                }
                is Int -> {
                    entry.put("type", "int")
                    entry.put("value", value)
                }
                is Long -> {
                    entry.put("type", "long")
                    entry.put("value", value)
                }
                is Float -> {
                    entry.put("type", "float")
                    entry.put("value", value.toDouble())
                }
                is Set<*> -> {
                    val arr = JSONArray()
                    value.filterIsInstance<String>().sorted().forEach { arr.put(it) }
                    entry.put("type", "string_set")
                    entry.put("value", arr)
                }
                else -> continue
            }
            out.put(key, entry)
        }
        return out
    }

    internal fun restoreSharedPreferences(prefs: SharedPreferences, entries: JSONObject) {
        val editor = prefs.edit().clear()
        val keys = entries.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = entries.optJSONObject(key) ?: continue
            when (entry.optString("type", "")) {
                "string" -> editor.putString(key, entry.optString("value", ""))
                "boolean" -> editor.putBoolean(key, entry.optBoolean("value", false))
                "int" -> editor.putInt(key, entry.optInt("value", 0))
                "long" -> editor.putLong(key, entry.optLong("value", 0L))
                "float" -> editor.putFloat(key, entry.optDouble("value", 0.0).toFloat())
                "string_set" -> {
                    val arr = entry.optJSONArray("value")
                    val set = linkedSetOf<String>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            set += arr.optString(i, "")
                        }
                    }
                    editor.putStringSet(key, set)
                }
            }
        }
        editor.commit()
    }

    private fun serializeMemory(m: GlobalMemoryEntity): JSONObject = JSONObject().apply {
        put("key", m.key)
        put("value", m.value)
        put("category", m.category)
        put("source", m.source)
        put("createdAt", m.createdAt)
        put("updatedAt", m.updatedAt)
        put("enabled", m.enabled)
    }

    private fun deserializeMemory(obj: JSONObject): GlobalMemoryEntity? {
        val key = obj.optString("key", "").trim()
        if (key.isEmpty()) return null
        val now = System.currentTimeMillis()
        return GlobalMemoryEntity(
            key = key,
            value = obj.optString("value", ""),
            category = obj.optString("category", ""),
            source = obj.optString("source", GlobalMemoryEntity.SOURCE_USER),
            createdAt = obj.optLong("createdAt", now),
            updatedAt = obj.optLong("updatedAt", now),
            enabled = obj.optBoolean("enabled", true),
        )
    }

    private fun serializeRoutine(r: RoutineEntity): JSONObject = JSONObject().apply {
        put("name", r.name)
        put("icon", r.icon)
        put("instruction", r.instruction)
        put("description", r.description ?: JSONObject.NULL)
        put("category", r.category)
        put("isPinned", r.isPinned)
        put("useCount", r.useCount)
        put("lastUsedAt", r.lastUsedAt ?: JSONObject.NULL)
        put("createdAt", r.createdAt)
        put("sortOrder", r.sortOrder)
        put("scheduleEnabled", r.scheduleEnabled)
        put("triggerType", r.triggerType ?: JSONObject.NULL)
        put("scheduleHour", r.scheduleHour ?: JSONObject.NULL)
        put("scheduleMinute", r.scheduleMinute ?: JSONObject.NULL)
        put("scheduleRepeatDays", r.scheduleRepeatDays ?: JSONObject.NULL)
        put("intervalMinutes", r.intervalMinutes ?: JSONObject.NULL)
        put("intervalStartHour", r.intervalStartHour ?: JSONObject.NULL)
        put("intervalEndHour", r.intervalEndHour ?: JSONObject.NULL)
        put("geoLatitude", r.geoLatitude ?: JSONObject.NULL)
        put("geoLongitude", r.geoLongitude ?: JSONObject.NULL)
        put("geoRadiusMeters", r.geoRadiusMeters?.toDouble() ?: JSONObject.NULL)
        put("geoTriggerOnEnter", r.geoTriggerOnEnter ?: JSONObject.NULL)
        put("geoLocationName", r.geoLocationName ?: JSONObject.NULL)
        put("lastTriggeredAt", r.lastTriggeredAt ?: JSONObject.NULL)
        put("nextTriggerAt", r.nextTriggerAt ?: JSONObject.NULL)
    }

    private fun deserializeRoutine(obj: JSONObject): RoutineEntity? {
        val name = obj.optString("name", "").trim()
        val instruction = obj.optString("instruction", "")
        if (name.isEmpty()) return null
        return RoutineEntity(
            name = name,
            icon = obj.optString("icon", "⚡"),
            instruction = instruction,
            description = obj.optNullableString("description"),
            category = obj.optString("category", "custom"),
            isPinned = obj.optBoolean("isPinned", false),
            useCount = obj.optInt("useCount", 0),
            lastUsedAt = obj.optNullableLong("lastUsedAt"),
            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
            sortOrder = obj.optInt("sortOrder", 0),
            scheduleEnabled = obj.optBoolean("scheduleEnabled", false),
            triggerType = obj.optNullableString("triggerType"),
            scheduleHour = obj.optNullableInt("scheduleHour"),
            scheduleMinute = obj.optNullableInt("scheduleMinute"),
            scheduleRepeatDays = obj.optNullableString("scheduleRepeatDays"),
            intervalMinutes = obj.optNullableInt("intervalMinutes"),
            intervalStartHour = obj.optNullableInt("intervalStartHour"),
            intervalEndHour = obj.optNullableInt("intervalEndHour"),
            geoLatitude = obj.optNullableDouble("geoLatitude"),
            geoLongitude = obj.optNullableDouble("geoLongitude"),
            geoRadiusMeters = obj.optNullableDouble("geoRadiusMeters")?.toFloat(),
            geoTriggerOnEnter = obj.optNullableBoolean("geoTriggerOnEnter"),
            geoLocationName = obj.optNullableString("geoLocationName"),
            lastTriggeredAt = obj.optNullableLong("lastTriggeredAt"),
            nextTriggerAt = obj.optNullableLong("nextTriggerAt"),
        )
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (has(key) && !isNull(key)) optString(key) else null

    private fun JSONObject.optNullableInt(key: String): Int? =
        if (has(key) && !isNull(key)) optInt(key) else null

    private fun JSONObject.optNullableLong(key: String): Long? =
        if (has(key) && !isNull(key)) optLong(key) else null

    private fun JSONObject.optNullableDouble(key: String): Double? =
        if (has(key) && !isNull(key)) optDouble(key) else null

    private fun JSONObject.optNullableBoolean(key: String): Boolean? =
        if (has(key) && !isNull(key)) optBoolean(key) else null

    private fun readTextFileIfPresent(file: File): String? =
        if (file.isFile) runCatching { file.readText(Charsets.UTF_8) }.getOrNull() else null

    private fun writeTextFile(file: File, content: String) {
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
    }

    internal fun isSafeFileName(name: String): Boolean =
        name.isNotBlank() &&
            !name.contains('/') &&
            !name.contains('\\') &&
            name != "." &&
            name != ".." &&
            !name.contains("..")

    private fun countJsonArrayInPref(
        prefsObj: JSONObject,
        prefName: String,
        key: String,
    ): Int {
        val raw = prefsObj.optJSONObject(prefName)
            ?.optJSONObject(key)
            ?.optString("value", "")
            .orEmpty()
        return countJsonArrayText(raw)
    }

    private fun countJsonArrayText(raw: String): Int {
        if (raw.isBlank()) return 0
        return runCatching { JSONArray(raw).length() }.getOrDefault(0)
    }

    private fun countMcpServers(raw: String): Int {
        if (raw.isBlank()) return 0
        return runCatching {
            val obj = JSONObject(raw)
            obj.optJSONObject("mcpServers")?.length()
                ?: obj.optJSONArray("servers")?.length()
                ?: obj.length()
        }.getOrDefault(0)
    }

    private fun applyThemeMode(mode: String) {
        val nightMode = when (mode) {
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            "dark" -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }
}
