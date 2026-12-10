package ai.sillygirl.engine

import ai.sillygirl.config.SubAgentConfig
import ai.sillygirl.config.SubAgentDefinition
import ai.sillygirl.config.SubAgentRoster
import ai.sillygirl.llm.LLMClientInterface
import ai.sillygirl.llm.ToolSchema
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class SubAgentRunnerTest {

    @Before
    fun useEnglishPrompts() {
        // Feedback assertions below read the English prompt strings; the JVM
        // running CI may default to zh.
        Locale.setDefault(Locale.US)
    }

    private class ScriptedClient(
        private val responses: ArrayDeque<List<Map<String, Any?>>>,
    ) : LLMClientInterface {
        val requests = mutableListOf<List<Map<String, Any>>>()
        var shutdownCalled = false

        override suspend fun chatWithTools(messages: List<Map<String, Any>>): Map<String, Any?> =
            chatWithToolsBatch(messages).first()

        override suspend fun chatWithToolsBatch(
            messages: List<Map<String, Any>>,
            mode: ToolSchema.Mode,
        ): List<Map<String, Any?>> {
            requests.add(messages)
            return responses.removeFirstOrNull() ?: emptyList()
        }

        override fun shutdown() {
            shutdownCalled = true
        }
    }

    private fun action(vararg pairs: Pair<String, Any?>): Map<String, Any?> =
        mapOf(*pairs)

    private fun limits(
        maxDepth: Int = 1,
        maxParallel: Int = 3,
        maxToolCalls: Int = 10,
        maxSteps: Int = 5,
    ): SubAgentConfig = SubAgentConfig(
        roster = SubAgentRoster.normalize(emptyList()),
        maxDepth = maxDepth,
        maxParallel = maxParallel,
        maxToolCallsPerTurn = maxToolCalls,
        maxStepsPerRun = maxSteps,
    )

    private fun runner(
        limits: SubAgentConfig,
        client: ScriptedClient,
        shells: MutableList<String> = mutableListOf(),
        memoryProvider: (suspend () -> List<ai.sillygirl.db.GlobalMemoryEntity>)? = null,
    ): SubAgentRunner = SubAgentRunner(
        limits = limits,
        llmClientFactory = { client },
        parallelSemaphore = Semaphore(limits.maxParallel.coerceAtLeast(1)),
        shellRunner = { command, _ ->
            shells.add(command)
            "ran: $command"
        },
        memoryProvider = memoryProvider,
    )

    @Test
    fun `global memories are injected into sub-agent system prompt`() = runTest {
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(action("action_type" to "finish", "thought" to "done")),
                )
            )
        )
        val memories = listOf(
            ai.sillygirl.db.GlobalMemoryEntity(
                id = 1L,
                key = "deploy_script",
                value = "Always run ./scripts/check.sh before finishing",
                category = "workflow",
                source = ai.sillygirl.db.GlobalMemoryEntity.SOURCE_USER,
                createdAt = 1L,
                updatedAt = 1L,
            )
        )
        val result = runner(limits(), client, memoryProvider = { memories }).run(
            SubAgentDefinition(name = "Researcher", description = "research"),
            "check repo",
            depth = 1,
        )

        assertTrue(result.success)
        val systemMsg = client.requests.first().first { it["role"] == "system" }["content"].toString()
        assertTrue(systemMsg.contains("<global_memory>"))
        assertTrue(systemMsg.contains("deploy_script: Always run ./scripts/check.sh before finishing"))
    }

    @Test
    fun `shell result is fed back and finish returns the thought`() = runTest {
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(action("action_type" to "shell", "command" to "echo hi", "thought" to "run")),
                    listOf(action("action_type" to "finish", "thought" to "the answer is 42")),
                )
            )
        )
        val shells = mutableListOf<String>()
        val result = runner(limits(), client, shells).run(
            SubAgentDefinition(name = "Researcher", description = "research"),
            "find the answer",
            depth = 1,
        )

        assertTrue(result.success)
        assertEquals("the answer is 42", result.summary)
        assertEquals(listOf("echo hi"), shells)
        assertEquals(2, result.steps)
        assertTrue(client.shutdownCalled)
        // The tool output must be visible to the second model call.
        assertTrue(client.requests[1].any { it["content"].toString().contains("ran: echo hi") })
    }

    @Test
    fun `a run at max depth refuses to delegate`() = runTest {
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(action("action_type" to "delegate", "agent_name" to "General Sub Agent", "task" to "do it")),
                    listOf(action("action_type" to "finish", "thought" to "done")),
                )
            )
        )
        val result = runner(limits(maxDepth = 1), client).run(
            SubAgentDefinition(name = "Researcher", description = "research"),
            "delegate deeper",
            depth = 1,
        )

        assertTrue(result.success)
        assertTrue(client.requests[1].any { it["content"].toString().contains("maximum recursion depth") })
    }

    @Test
    fun `the per-turn tool call cap drops the excess`() = runTest {
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(
                        action("action_type" to "shell", "command" to "one"),
                        action("action_type" to "shell", "command" to "two"),
                        action("action_type" to "shell", "command" to "three"),
                    ),
                    listOf(action("action_type" to "finish", "thought" to "done")),
                )
            )
        )
        val shells = mutableListOf<String>()
        val result = runner(limits(maxToolCalls = 2), client, shells).run(
            SubAgentDefinition(name = "Researcher", description = "research"),
            "run three",
            depth = 1,
        )

        assertTrue(result.success)
        assertEquals(listOf("one", "two"), shells)
        assertTrue(client.requests[1].any { it["content"].toString().contains("1 were not executed") })
    }

    @Test
    fun `a UI action is refused instead of controlling the screen`() = runTest {
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(action("action_type" to "tap", "x" to 1, "y" to 2)),
                    listOf(action("action_type" to "finish", "thought" to "done")),
                )
            )
        )
        val result = runner(limits(), client).run(
            SubAgentDefinition(name = "Researcher", description = "research"),
            "tap it",
            depth = 1,
        )

        assertTrue(result.success)
        assertTrue(client.requests[1].any { it["content"].toString().contains("cannot control the phone screen") })
    }

    @Test
    fun `nested delegation does not deadlock when only one slot is allowed`() = runTest {
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(
                        action(
                            "action_type" to "delegate",
                            "agent_name" to "General Sub Agent",
                            "task" to "inner work",
                        )
                    ),
                    listOf(action("action_type" to "finish", "thought" to "inner result")),
                    listOf(action("action_type" to "finish", "thought" to "outer result")),
                )
            )
        )
        val result = runner(limits(maxDepth = 2, maxParallel = 1), client).run(
            SubAgentDefinition(name = "Researcher", description = "research"),
            "outer work",
            depth = 0,
        )

        assertTrue(result.success)
        assertEquals("outer result", result.summary)
        assertEquals(3, client.requests.size)
    }

    @Test
    fun `no tool call is a failure`() = runTest {
        val client = ScriptedClient(ArrayDeque(listOf(emptyList())))
        val result = runner(limits(), client).run(
            SubAgentDefinition(name = "Researcher", description = "research"),
            "do something",
            depth = 1,
        )

        assertFalse(result.success)
    }
}
