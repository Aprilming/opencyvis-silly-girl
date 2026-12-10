package ai.sillygirl.sandbox

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Read-only mirror of the commands the agent runs in the Linux sandbox.
 *
 * The agent executes through [ExecutionCoordinator]'s pipe-backed shells,
 * while `TerminalActivity` renders its own PTY shell. They share the guest
 * filesystem, but neither sees the other's stdout — so without this bus a
 * user watching the terminal sees none of the agent's work.
 *
 * [Sandbox.runShell] publishes started/output/finished events here.
 * `TerminalActivity` subscribes and renders them; user input never goes
 * through this bus and is still written to the PTY.
 *
 * Events carry a monotonically increasing [Event.seq] so a collector can take
 * [snapshot] first, then subscribe to [events], and skip events it has
 * already drawn without losing or duplicating lines.
 */
object AgentShellConsole {

    /**
     * Number of events kept for a terminal that opens after the agent has
     * already been working. Bounded because a chatty command can emit
     * thousands of lines.
     */
    private const val HISTORY_LIMIT = 400

    /** Replayed to every new collector; [Event.seq] filters the overlap. */
    private const val LIVE_REPLAY = 64

    /**
     * A single command/output line is capped before it enters the history.
     * History is bounded by event count, so one huge line would otherwise pin
     * an arbitrarily large string for as long as the app process lives.
     */
    private const val MAX_TEXT_CHARS = 4_096

    sealed interface Event {
        val seq: Long
        val commandId: Long
    }

    data class Started(
        override val seq: Long,
        override val commandId: Long,
        val command: String,
        val timeoutMs: Long,
    ) : Event

    data class Output(
        override val seq: Long,
        override val commandId: Long,
        val line: String,
    ) : Event

    data class Finished(
        override val seq: Long,
        override val commandId: Long,
        val exitCode: Int,
        val durationMs: Long,
    ) : Event

    private val nextCommandId = AtomicLong(0)
    private val nextSeq = AtomicLong(0)

    private val historyLock = Any()
    private val history = ArrayDeque<Event>(HISTORY_LIMIT)

    private val _events = MutableSharedFlow<Event>(
        replay = LIVE_REPLAY,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<Event> = _events.asSharedFlow()

    /**
     * Announce a command and return its id. The caller must pass that id to
     * [output] and [finished] so concurrent commands stay distinguishable.
     */
    fun started(command: String, timeoutMs: Long): Long {
        val commandId = nextCommandId.incrementAndGet()
        publish(Started(nextSeq.incrementAndGet(), commandId, capText(command), timeoutMs))
        return commandId
    }

    fun output(commandId: Long, line: String) {
        publish(Output(nextSeq.incrementAndGet(), commandId, capText(line)))
    }

    fun finished(commandId: Long, exitCode: Int, durationMs: Long) {
        publish(Finished(nextSeq.incrementAndGet(), commandId, exitCode, durationMs))
    }

    /** Events currently in the bounded history, oldest first. */
    fun snapshot(): List<Event> = synchronized(historyLock) { history.toList() }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun clear() {
        synchronized(historyLock) { history.clear() }
        _events.resetReplayCache()
    }

    private fun publish(event: Event) {
        // Emit while holding the lock so the flow sees events in the same
        // order as the history, even when concurrent commands publish from
        // different IO threads. tryEmit only touches a buffer, so no
        // subscriber code runs under the lock.
        synchronized(historyLock) {
            history.addLast(event)
            while (history.size > HISTORY_LIMIT) history.removeFirst()
            _events.tryEmit(event)
        }
    }

    private fun capText(text: String): String =
        if (text.length <= MAX_TEXT_CHARS) text
        else text.take(MAX_TEXT_CHARS) + " …[truncated]"
}
