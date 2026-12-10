package ai.sillygirl.sandbox

import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentShellConsoleTest {

    @Before
    fun setUp() {
        AgentShellConsole.clear()
    }

    @Test
    fun lifecycleEventsAreRecordedInOrder() {
        val commandId = AgentShellConsole.started("echo hi", 1_000)
        AgentShellConsole.output(commandId, "hi")
        AgentShellConsole.finished(commandId, 0, 5)

        val events = AgentShellConsole.snapshot()
        assertEquals(3, events.size)
        assertTrue(events[0] is AgentShellConsole.Started)
        assertTrue(events[1] is AgentShellConsole.Output)
        assertTrue(events[2] is AgentShellConsole.Finished)
        assertTrue(events[0].seq < events[1].seq)
        assertTrue(events[1].seq < events[2].seq)
        assertTrue(events.all { it.commandId == commandId })
    }

    @Test
    fun historyIsBounded() {
        val commandId = AgentShellConsole.started("yes", 1_000)
        repeat(1_000) { AgentShellConsole.output(commandId, "line $it") }
        AgentShellConsole.finished(commandId, 0, 1)

        val events = AgentShellConsole.snapshot()
        assertTrue("history should be capped", events.size <= 400)
        assertTrue("newest event must survive", events.last() is AgentShellConsole.Finished)
    }

    @Test
    fun liveCollectorSeesStartedOutputAndFinished() = runTest {
        AgentShellConsole.events.test {
            val commandId = AgentShellConsole.started("echo hi", 1_000)
            val started = awaitItem() as AgentShellConsole.Started
            assertEquals(commandId, started.commandId)
            assertEquals("echo hi", started.command)

            AgentShellConsole.output(commandId, "hi")
            val output = awaitItem() as AgentShellConsole.Output
            assertEquals(commandId, output.commandId)
            assertEquals("hi", output.line)

            AgentShellConsole.finished(commandId, 0, 5)
            val finished = awaitItem() as AgentShellConsole.Finished
            assertEquals(commandId, finished.commandId)
            assertEquals(0, finished.exitCode)
            assertEquals(5, finished.durationMs)

            cancelAndIgnoreRemainingEvents()
        }
    }
}
