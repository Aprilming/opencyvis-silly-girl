package ai.sillygirl.sandbox

import android.content.Context
import android.util.Log

/**
 * Entry point for the on-device Alpine Linux sandbox.
 *
 * The sandbox is the same PRoot-based Linux environment OpenMinis ships: a
 * bundled aarch64 Alpine rootfs runs under a bundled proot binary, giving the
 * agent and the user a real shell (installing packages, running scripts,
 * working with files) without root.
 */
object Sandbox {

    private const val TAG = "Sandbox"

    /** Session id shared by the agent's shell and the interactive terminal. */
    const val DEFAULT_SESSION = "default"

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        ExecutionCoordinator.init(context.applicationContext)
    }

    fun isReady(): Boolean = PRootKernel.isBooted

    /**
     * Run a command in the sandbox. Boots the sandbox on first use.
     *
     * This is intentionally the warm-shell path (ExecutionCoordinator), so
     * package installs and consecutive commands reuse the same guest shell.
     */
    suspend fun runShell(
        command: String,
        timeoutMs: Long = 600_000L,
        lineCallback: ((String) -> Unit)? = null,
    ): ExecutionCoordinator.CommandResult {
        val context = appContext ?: error("Sandbox.init(context) was not called")
        if (!PRootKernel.isBooted) PRootKernel.boot(context)

        // Mirror the command and its streamed output for the interactive
        // terminal. The terminal renders its own PTY, so without this a user
        // watching it sees nothing while the agent is working. Every agent
        // shell call (main loop, parallel actions, sub-agents) goes through
        // here, which keeps the mirror complete.
        val commandId = AgentShellConsole.started(command, timeoutMs)
        val startedAt = System.currentTimeMillis()
        var finished = false
        try {
            val result = ExecutionCoordinator.execute(
                sessionId = DEFAULT_SESSION,
                command = command,
                timeout = timeoutMs,
                lineCallback = { line ->
                    AgentShellConsole.output(commandId, line)
                    lineCallback?.invoke(line)
                },
            )
            AgentShellConsole.finished(commandId, result.exitCode, result.durationMs)
            finished = true
            return result
        } finally {
            // Cancellation / unexpected throw: close the terminal block so the
            // mirror never leaves a command looking like it is still running.
            if (!finished) {
                AgentShellConsole.finished(
                    commandId,
                    exitCode = -1,
                    durationMs = System.currentTimeMillis() - startedAt,
                )
            }
        }
    }

    fun stopCurrentCommand() {
        if (!PRootKernel.isBooted) return
        runCatching { ExecutionCoordinator.stopCurrentCommand(DEFAULT_SESSION) }
            .onFailure { Log.w(TAG, "stopCurrentCommand failed: ${it.message}") }
    }

    /** Format a command result for the model. */
    fun formatResult(result: ExecutionCoordinator.CommandResult): String {
        val body = result.output.trimEnd()
        val status = if (result.exitCode == 0) "ok" else "exit ${result.exitCode}"
        return buildString {
            append(body.ifEmpty { "(no output)" })
            append("\n[")
            append(status)
            append(", ")
            append(result.durationMs)
            append("ms]")
        }
    }

    fun rootfsManager(context: Context): RootfsManager = RootfsManager.getInstance(context)

    fun nativeDir(context: Context): java.io.File =
        java.io.File(context.applicationInfo.nativeLibraryDir)
}
