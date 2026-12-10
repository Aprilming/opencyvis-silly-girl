package ai.sillygirl.engine

/**
 * Parsing for Claude-style slash invocations typed into the composer.
 *
 * A leading "/" (or full-width "／") followed by a token and an optional
 * argument body is treated as a command invocation:
 *
 *   /weather             → token="weather", rest=""
 *   /weather 北京 明天    → token="weather", rest="北京 明天"
 *
 * The caller decides whether the token names a skill (AgentEngine) or a
 * built-in command (ControlPanelActivity). Unknown names fall through to the
 * normal instruction path.
 */
object SlashCommands {

    data class Invocation(val token: String, val rest: String)

    data class HelpEntry(val command: String, val description: String)

    fun parse(text: String): Invocation? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val command = when {
            trimmed.startsWith("/") -> trimmed.substring(1)
            trimmed.startsWith("／") -> trimmed.substring(1)
            else -> return null
        }
        if (command.isEmpty()) return null
        val split = command.indexOfFirst { it.isWhitespace() }
        val token = if (split < 0) command else command.substring(0, split)
        if (token.isEmpty()) return null
        val rest = if (split < 0) "" else command.substring(split + 1).trim()
        return Invocation(token, rest)
    }

    /**
     * Format the `/help` output as Markdown listing built-in commands followed
     * by all currently enabled skill commands.
     */
    fun formatHelp(
        builtInTitle: String,
        builtInCommands: List<HelpEntry>,
        skillsTitle: String,
        skillCommands: List<HelpEntry>,
        noSkillsText: String,
    ): String = buildString {
        append("### ").append(builtInTitle).append('\n')
        for (entry in builtInCommands) {
            append("- `").append(entry.command).append("`")
            if (entry.description.isNotBlank()) {
                append(" — ").append(entry.description.trim())
            }
            append('\n')
        }
        append("\n### ").append(skillsTitle).append('\n')
        if (skillCommands.isEmpty()) {
            append(noSkillsText)
        } else {
            for ((index, entry) in skillCommands.withIndex()) {
                if (index > 0) append('\n')
                append("- `").append(entry.command).append("`")
                if (entry.description.isNotBlank()) {
                    append(" — ").append(entry.description.trim())
                }
            }
        }
    }.trimEnd()
}
