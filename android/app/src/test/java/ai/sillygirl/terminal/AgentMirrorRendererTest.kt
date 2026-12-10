package ai.sillygirl.terminal

import ai.sillygirl.sandbox.AgentShellConsole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMirrorRendererTest {

    @Test
    fun startedBlockNamesTheCommandAndIndentsContinuationLines() {
        val text = AgentMirrorRenderer.render(
            AgentShellConsole.Started(seq = 1, commandId = 7, command = "apk add curl\napk update", timeoutMs = 1_000)
        )
        assertTrue(text.contains("[agent #7] $"))
        assertTrue(text.contains("apk add curl"))
        assertTrue(text.contains("\n    apk update"))
    }

    @Test
    fun outputIsPrefixedAndEndsWithCrlf() {
        val text = AgentMirrorRenderer.render(
            AgentShellConsole.Output(seq = 2, commandId = 7, line = "hello")
        )
        assertTrue(text.contains("hello"))
        assertTrue(text.endsWith("\r\n"))
    }

    @Test
    fun outputCannotInjectTerminalEscapesOrControlBytes() {
        assertEquals(
            "ok done",
            AgentMirrorRenderer.sanitizeLine("\u001B[2J\u001B[31mok\u0007 done\r"),
        )
    }

    @Test
    fun exitStatusIsColouredByResult() {
        val ok = AgentMirrorRenderer.render(
            AgentShellConsole.Finished(seq = 3, commandId = 7, exitCode = 0, durationMs = 12)
        )
        val failed = AgentMirrorRenderer.render(
            AgentShellConsole.Finished(seq = 4, commandId = 8, exitCode = 127, durationMs = 12)
        )
        assertTrue(ok.contains("\u001B[36m"))
        assertTrue(ok.contains("exit 0"))
        assertTrue(failed.contains("\u001B[31m"))
        assertTrue(failed.contains("exit 127"))
        assertFalse(ok.contains("\u001B[31m"))
    }
}
