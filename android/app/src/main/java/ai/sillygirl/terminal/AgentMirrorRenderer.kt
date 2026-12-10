package ai.sillygirl.terminal

import ai.sillygirl.sandbox.AgentShellConsole

/**
 * Turns [AgentShellConsole] events into bytes for the interactive terminal.
 *
 * The agent's output is untrusted terminal input: it is stripped of escape
 * sequences and control bytes so a command cannot clear the screen, move the
 * cursor, or overwrite whatever the user is typing. Each line is also
 * prefixed, because the mirror shares one screen with the PTY prompt.
 */
object AgentMirrorRenderer {

    private const val ESC = "\u001B"
    private const val RESET = "$ESC[0m"
    private const val AGENT = "$ESC[36m"   // cyan
    private const val OUTPUT_BAR = "$ESC[90m" // bright black
    private const val FAILURE = "$ESC[31m" // red

    private val CSI = Regex("""\x1B\[[0-9;?]*[ -/]*[@-~]""")
    private val OSC = Regex("""\x1B\][^\x07]*(?:\x07|\x1B\\)""")

    fun render(event: AgentShellConsole.Event): String = when (event) {
        is AgentShellConsole.Started -> buildString {
            append("\r\n")
            append(AGENT)
            append("[agent #").append(event.commandId).append("] $ ")
            append(RESET)
            // Keep a multi-line command inside the agent block.
            append(event.command.replace("\n", "\n    "))
            append("\r\n")
        }

        is AgentShellConsole.Output -> {
            val line = sanitizeLine(event.line)
            if (line.isEmpty()) "\r\n" else "$OUTPUT_BAR  │ $RESET$line\r\n"
        }

        is AgentShellConsole.Finished -> buildString {
            append(if (event.exitCode == 0) AGENT else FAILURE)
            append("[agent #").append(event.commandId).append("] exit ")
            append(event.exitCode).append(" (").append(event.durationMs).append(" ms)")
            append(RESET).append("\r\n")
        }
    }

    /** Strip ANSI/VT escapes and control bytes, keeping tabs and normal text. */
    internal fun sanitizeLine(raw: String): String {
        return OSC.replace(CSI.replace(raw, ""), "")
            .filter { it == '\t' || it.code >= 0x20 }
    }
}
