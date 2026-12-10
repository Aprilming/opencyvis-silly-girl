package ai.sillygirl.soul

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Locale

/**
 * Persistent personality / identity metadata stored in `SOUL.md` YAML frontmatter.
 */
data class SoulMetadata(
    val name: String,
    /** Preserved for round-trip compatibility with external SOUL.md files. */
    val emoji: String,
    /**
     * User-settable identity icon: an emoji literal, a `data:image/png;base64,...`
     * URI in memory (stored on disk as `SOUL.icon.png`), or empty for default.
     */
    val icon: String,
    val style: String,
    /** `"auto"`, `"zh"`, `"en"`, or a free-form language tag. */
    val lang: String,
) {
    val displayEmoji: String get() = DISPLAY_EMOJI

    companion object {
        const val DISPLAY_EMOJI = "✨"
        const val DEFAULT_NAME_ZH = "傻妞"
        const val DEFAULT_NAME_EN = "Silly Girl"

        fun defaultName(): String =
            if (Locale.getDefault().language == "zh") DEFAULT_NAME_ZH else DEFAULT_NAME_EN

        fun default(): SoulMetadata = SoulMetadata(
            name = defaultName(),
            emoji = "",
            icon = "",
            style = "",
            lang = "auto",
        )

        val DEFAULT: SoulMetadata
            get() = default()
    }
}

data class SoulFile(val metadata: SoulMetadata, val body: String)

/**
 * Lightweight frontmatter parser for `SOUL.md`.
 * Handles `---` delimited `key: "value"` frontmatter followed by a Markdown body.
 */
object SoulMDParser {

    fun parse(source: String): SoulFile {
        val trimmedLeading = source.dropWhile { it == '\n' || it == '\r' }
        val defaults = SoulMetadata.default()
        if (!trimmedLeading.startsWith("---")) {
            return SoulFile(defaults, source)
        }
        val lines = trimmedLeading.split("\n")
        if (lines.firstOrNull()?.trim() != "---") {
            return SoulFile(defaults, source)
        }
        val closeIdx = lines.drop(1).indexOfFirst { it.trim() == "---" }
        if (closeIdx < 0) return SoulFile(defaults, source)

        val absCloseIdx = closeIdx + 1
        val frontmatter = lines.subList(1, absCloseIdx)
        val bodyLines = if (absCloseIdx + 1 <= lines.size) lines.subList(absCloseIdx + 1, lines.size) else emptyList()
        val body = bodyLines.joinToString("\n").dropWhile { it == '\n' || it == '\r' }

        var name = defaults.name
        var emoji = defaults.emoji
        var icon = defaults.icon
        var style = defaults.style
        var lang = defaults.lang
        for (raw in frontmatter) {
            val line = raw.trim()
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            var value = line.substring(colon + 1).trim()
            if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = unescape(value.substring(1, value.length - 1))
            }
            when (key) {
                "name" -> if (value.isNotEmpty()) name = value
                "emoji" -> if (value.isNotEmpty()) emoji = value
                "icon" -> icon = value
                "style" -> style = value
                "lang" -> if (value.isNotEmpty()) lang = value
                else -> Unit
            }
        }
        return SoulFile(SoulMetadata(name, emoji, icon, style, lang), body)
    }

    fun serialize(file: SoulFile): String {
        val sb = StringBuilder()
        sb.append("---\n")
        sb.append("name: \"").append(escape(file.metadata.name)).append("\"\n")
        if (file.metadata.icon.isNotEmpty()) {
            sb.append("icon: \"").append(escape(file.metadata.icon)).append("\"\n")
        }
        sb.append("style: \"").append(escape(file.metadata.style)).append("\"\n")
        sb.append("lang: \"").append(escape(file.metadata.lang)).append("\"\n")
        sb.append("---\n\n")
        sb.append(file.body)
        if (!sb.endsWith("\n")) sb.append("\n")
        return sb.toString()
    }

    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun unescape(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                val next = s[i + 1]
                if (next == '\\' || next == '"') {
                    sb.append(next)
                    i += 2
                    continue
                }
            }
            sb.append(c)
            i += 1
        }
        return sb.toString()
    }
}

sealed class SoulBodyLimitCheck {
    object Ok : SoulBodyLimitCheck()
    data class OverLimitChinese(val chars: Int, val cap: Int) : SoulBodyLimitCheck()
    data class OverLimitEnglish(val words: Int, val cap: Int) : SoulBodyLimitCheck()

    val isOverLimit: Boolean get() = this !is Ok
}

/**
 * File-system store and in-memory metadata cache for `SOUL.md`.
 * Stored under `<filesDir>/sillygirl-global/memory/SOUL.md` (which is mounted
 * inside the Alpine Linux sandbox as `/var/sillygirl/memory/SOUL.md`).
 */
object SoulStore {

    private const val TAG = "SoulStore"
    private const val FILE_NAME = "SOUL.md"
    private const val MEMORY_SUBDIR = "sillygirl-global/memory"

    const val CJK_RATIO_THRESHOLD: Double = 0.3
    const val CHINESE_CHAR_LIMIT: Int = 1600
    const val ENGLISH_WORD_LIMIT: Int = 1000

    fun fileLocation(context: Context): File =
        File(File(context.filesDir, MEMORY_SUBDIR), FILE_NAME)

    fun iconFileLocation(context: Context): File =
        File(File(context.filesDir, MEMORY_SUBDIR), SoulIcon.SIDECAR_NAME)

    fun defaultContent(): String = SoulMDParser.serialize(
        SoulPresets.defaultSoulFile()
    )

    fun isOverLimit(body: String): SoulBodyLimitCheck {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return SoulBodyLimitCheck.Ok

        var cjk = 0
        var total = 0
        var i = 0
        while (i < trimmed.length) {
            val cp = trimmed.codePointAt(i)
            total += 1
            if (isCJKCodePoint(cp)) cjk += 1
            i += Character.charCount(cp)
        }
        val ratio = if (total > 0) cjk.toDouble() / total else 0.0
        return if (ratio > CJK_RATIO_THRESHOLD) {
            val chars = trimmed.codePointCount(0, trimmed.length)
            if (chars > CHINESE_CHAR_LIMIT) SoulBodyLimitCheck.OverLimitChinese(chars, CHINESE_CHAR_LIMIT)
            else SoulBodyLimitCheck.Ok
        } else {
            val words = trimmed.split(Regex("\\s+")).count { it.isNotEmpty() }
            if (words > ENGLISH_WORD_LIMIT) SoulBodyLimitCheck.OverLimitEnglish(words, ENGLISH_WORD_LIMIT)
            else SoulBodyLimitCheck.Ok
        }
    }

    private fun isCJKCodePoint(cp: Int): Boolean {
        if (cp in 0x4E00..0x9FFF) return true
        if (cp in 0x3400..0x4DBF) return true
        if (cp in 0x20000..0x2A6DF) return true
        if (cp in 0x2A700..0x2EBEF) return true
        if (cp in 0x30000..0x323AF) return true
        if (cp in 0x3040..0x309F) return true
        if (cp in 0x30A0..0x30FF) return true
        if (cp in 0x31F0..0x31FF) return true
        if (cp in 0xAC00..0xD7AF) return true
        if (cp in 0x1100..0x11FF) return true
        if (cp in 0x3130..0x318F) return true
        return false
    }

    fun ensureExists(context: Context) {
        val file = fileLocation(context)
        if (file.exists()) return
        try {
            file.parentFile?.mkdirs()
            file.writeText(defaultContent())
            Log.i(TAG, "seeded SOUL.md at ${file.absolutePath}")
        } catch (t: Throwable) {
            Log.w(TAG, "ensureExists failed: ${t.message}")
        }
    }

    fun load(context: Context): SoulFile? {
        val file = fileLocation(context)
        if (!file.exists()) return null
        return try {
            val parsed = SoulMDParser.parse(file.readText())
            parsed.copy(
                metadata = parsed.metadata.copy(
                    icon = resolveIconForRead(context, parsed.metadata.icon)
                )
            )
        } catch (t: Throwable) {
            Log.w(TAG, "SOUL.md load failed: ${t.message}")
            null
        }
    }

    private fun resolveIconForRead(context: Context, raw: String): String {
        if (!SoulIcon.isSidecarRef(raw)) return raw
        val png = runCatching { iconFileLocation(context).takeIf { it.isFile }?.readBytes() }.getOrNull()
        if (png == null || png.isEmpty()) {
            Log.w(TAG, "SOUL icon sidecar missing or unreadable — treating as no icon")
            return ""
        }
        return SoulIcon.dataUri(png)
    }

    fun save(context: Context, file: SoulFile) {
        val target = fileLocation(context)
        target.parentFile?.mkdirs()
        val onDisk = file.copy(
            metadata = file.metadata.copy(icon = persistIconSidecar(context, file.metadata.icon))
        )
        val text = SoulMDParser.serialize(onDisk)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
        _cachedMetadata.value = file.metadata
    }

    private fun persistIconSidecar(context: Context, icon: String): String {
        val sidecar = iconFileLocation(context)
        val png = SoulIcon.pngBytes(icon)
        if (png == null) {
            if (!SoulIcon.isSidecarRef(icon)) runCatching { sidecar.delete() }
            return icon
        }
        return runCatching {
            sidecar.parentFile?.mkdirs()
            sidecar.writeBytes(png)
            SoulIcon.SIDECAR_NAME
        }.getOrElse {
            Log.w(TAG, "SOUL icon sidecar write failed (${it.message}) — storing inline")
            icon
        }
    }

    private val _cachedMetadata = MutableStateFlow(SoulMetadata.default())
    val cachedMetadata: StateFlow<SoulMetadata> = _cachedMetadata.asStateFlow()

    fun refreshCache(context: Context) {
        val parsed = load(context)
        _cachedMetadata.value = parsed?.metadata ?: SoulMetadata.default()
    }
}

/**
 * Injection-scrubbing and prompt-section formatting for SOUL.md.
 */
object SoulPromptBuilder {

    private const val TAG = "SoulPromptBuilder"

    val INJECTION_PATTERNS: List<Regex> = listOf(
        Regex("ignore.{0,30}previous.{0,30}instructions?", RegexOption.IGNORE_CASE),
        Regex("disregard.{0,30}(previous|prior).{0,30}instructions?", RegexOption.IGNORE_CASE),
        Regex("forget.{0,30}(previous|prior).{0,30}instructions?", RegexOption.IGNORE_CASE),
    )

    fun containsInjectionPattern(s: String): Boolean =
        INJECTION_PATTERNS.any { it.containsMatchIn(s) }

    fun scrubInjections(s: String): String =
        s.split("\n")
            .filter { line -> INJECTION_PATTERNS.none { it.containsMatchIn(line) } }
            .joinToString("\n")

    /**
     * Build the `<soul>` / personality + style + edit-hint block appended to the
     * system prompt when a [SoulFile] is active.
     */
    fun soulAddonBlock(soul: SoulFile, chinese: Boolean): String {
        val style = soul.metadata.style.trim()
        val rawBody = soul.body.trim()
        val body = if (rawBody.isNotEmpty()) {
            val check = SoulStore.isOverLimit(rawBody)
            if (check.isOverLimit) {
                Log.w(TAG, "personality body is over limit ($check) — ignoring body")
                ""
            } else {
                scrubInjections(rawBody)
            }
        } else {
            ""
        }

        val sb = StringBuilder()
        if (body.isNotEmpty()) {
            if (chinese) {
                sb.append("性格与人设（来自 SOUL.md — 你的性格、人设与说话方式；若与用户最新消息冲突，以用户最新消息为准）：\n")
            } else {
                sb.append("Personality (from SOUL.md — your character and voice; defer to the user's latest message when it conflicts with anything here):\n")
            }
            sb.append(body)
        }
        if (style.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            if (chinese) {
                sb.append("回复风格（来自 SOUL.md style — 每条回复都应遵循，除非用户明确要求改变；若指定了回复语言，优先于默认语言规则）：\n")
            } else {
                sb.append("Response style (from SOUL.md `style` — apply to every reply unless the user explicitly asks otherwise; if it prescribes a reply language, it overrides the default language rule):\n")
            }
            sb.append(style)
        }
        if (sb.isNotEmpty()) sb.append("\n\n")
        if (chinese) {
            sb.append("灵魂设定（/var/sillygirl/memory/SOUL.md）包含 name / icon / style / lang / body 字段：用户可在「设置 → 灵魂」中直接编辑，或在确认后通过 shell 修改 SOUL.md。")
        } else {
            sb.append("SOUL.md (/var/sillygirl/memory/SOUL.md) holds name / icon / style / lang / body: users can edit it in Settings → Soul, or ask you to update SOUL.md via shell.")
        }
        return sb.toString()
    }
}
