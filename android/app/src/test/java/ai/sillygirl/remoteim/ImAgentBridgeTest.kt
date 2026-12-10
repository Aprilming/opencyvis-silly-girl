package ai.sillygirl.remoteim

import ai.sillygirl.AgentService
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.engine.AgentState
import ai.sillygirl.engine.StepResult
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImAgentBridgeTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var manager: ImChannelManager
    private lateinit var config: ConfigRepository
    private lateinit var stringProvider: ImStringProvider
    private lateinit var bridge: ImAgentBridge

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        manager = mockk(relaxed = true)
        config = mockk(relaxed = true)
        stringProvider = mockk(relaxed = true)
        every { config.imProgressIntervalSeconds } returns 15
        bridge = ImAgentBridge(manager, config, stringProvider)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun step(step: Int, thought: String) = StepResult(
        step = step,
        actionType = "click",
        thought = thought,
        success = true,
        detail = "",
        durationMs = 0,
        completed = false
    )

    @Test
    fun `other channels send the thought then the step screenshot`() =
        runTest(dispatcher.scheduler) {
            bridge.bindActiveSession("telegram", "chat-1")

            bridge.onStepResult(step(1, "clicked search"))
            advanceUntilIdle()
            coVerify(exactly = 1) {
                manager.sendText("telegram", "chat-1", "clicked search", false)
            }

            val bytes = byteArrayOf(9)
            bridge.onStepScreenshot(bytes)
            advanceUntilIdle()
            coVerify(exactly = 1) { manager.sendPhoto("telegram", "chat-1", bytes, "", false) }
        }

    @Test
    fun `other channels throttle progress updates to the interval`() =
        runTest(dispatcher.scheduler) {
            bridge.bindActiveSession("telegram", "chat-1")

            bridge.onStepResult(step(1, "first"))
            bridge.onStepScreenshot(byteArrayOf(1))
            advanceUntilIdle()
            coVerify(exactly = 1) { manager.sendText("telegram", "chat-1", "first", false) }
            coVerify(exactly = 1) {
                manager.sendPhoto("telegram", "chat-1", byteArrayOf(1), "", false)
            }

            bridge.onStepResult(step(2, "second"))
            bridge.onStepScreenshot(byteArrayOf(2))
            advanceTimeBy(5_000)
            runCurrent()

            // Still inside the 15s window — nothing new goes out.
            coVerify(exactly = 0) { manager.sendText("telegram", "chat-1", "second", false) }
            coVerify(exactly = 0) {
                manager.sendPhoto("telegram", "chat-1", byteArrayOf(2), "", false)
            }

            advanceUntilIdle()
            coVerify(exactly = 1) { manager.sendText("telegram", "chat-1", "second", false) }
            coVerify(exactly = 1) {
                manager.sendPhoto("telegram", "chat-1", byteArrayOf(2), "", false)
            }
        }

    @Test
    fun `qq holds the step screenshot until the task completes`() =
        runTest(dispatcher.scheduler) {
            bridge.bindActiveSession("qq", "chat-1")
            every { stringProvider.notifyTaskComplete("done") } returns "task complete"

            bridge.onStepResult(step(1, "opened settings"))
            advanceUntilIdle()
            coVerify(exactly = 1) { manager.sendText("qq", "chat-1", "opened settings", false) }

            val frame = byteArrayOf(1, 2, 3)
            bridge.onStepScreenshot(frame)
            advanceUntilIdle()
            // No per-step photo on QQ.
            coVerify(exactly = 0) { manager.sendPhoto(any(), any(), any(), any(), any()) }

            bridge.onStateChanged(AgentState.Paused)
            bridge.onStateChanged(AgentState.Idle("done"))
            advanceUntilIdle()

            coVerify(exactly = 1) {
                manager.sendPhoto("qq", "chat-1", frame, "task complete", true)
            }
        }

    @Test
    fun `qq delivers only the newest held frame`() =
        runTest(dispatcher.scheduler) {
            bridge.bindActiveSession("qq", "chat-1")

            val firstFrame = byteArrayOf(1)
            val latestFrame = byteArrayOf(2)
            bridge.onStepScreenshot(firstFrame)
            bridge.onStepScreenshot(latestFrame)

            bridge.onStateChanged(AgentState.Paused)
            bridge.onStateChanged(AgentState.Idle(null))
            advanceUntilIdle()

            coVerify(exactly = 1) { manager.sendPhoto("qq", "chat-1", latestFrame, any(), true) }
            coVerify(exactly = 0) { manager.sendPhoto("qq", "chat-1", firstFrame, any(), any()) }
        }

    @Test
    fun `continue mode reuses last conversation per channel and persists resolved id`() =
        runTest(dispatcher.scheduler) {
            val svc = mockk<AgentService>(relaxed = true)
            every { svc.engineFlow } returns MutableStateFlow(null)
            every { config.imSessionMode } returns ConfigRepository.IM_SESSION_CONTINUE
            every { config.getImChannelConversationId("feishu") } returns 42L
            val callbackSlot = slot<(Long) -> Unit>()
            every {
                svc.startAgent(
                    instruction = any(),
                    conversationId = any(),
                    imageBase64 = any(),
                    reasoningEffortOverride = any(),
                    permissionModeOverride = any(),
                    autoRestart = any(),
                    onConversationResolved = capture(callbackSlot),
                )
            } answers {
                callbackSlot.captured.invoke(42L)
            }

            bridge.bind(svc)
            bridge.bindActiveSession("feishu", "ou_1")
            bridge.startTask("follow up")

            verify(exactly = 1) {
                svc.startAgent(
                    instruction = "follow up",
                    conversationId = 42L,
                    imageBase64 = isNull(),
                    reasoningEffortOverride = any(),
                    permissionModeOverride = any(),
                    autoRestart = false,
                    onConversationResolved = any(),
                )
            }
            verify(exactly = 1) { config.setImChannelConversationId("feishu", 42L) }
        }

    @Test
    fun `new session mode always starts with null conversationId`() =
        runTest(dispatcher.scheduler) {
            val svc = mockk<AgentService>(relaxed = true)
            every { svc.engineFlow } returns MutableStateFlow(null)
            every { config.imSessionMode } returns ConfigRepository.IM_SESSION_NEW
            every { config.getImChannelConversationId("feishu") } returns 42L

            bridge.bind(svc)
            bridge.bindActiveSession("feishu", "ou_1")
            bridge.startTask("fresh task")

            verify(exactly = 1) {
                svc.startAgent(
                    instruction = "fresh task",
                    conversationId = isNull(),
                    imageBase64 = isNull(),
                    reasoningEffortOverride = any(),
                    permissionModeOverride = any(),
                    autoRestart = false,
                    onConversationResolved = any(),
                )
            }
        }

    @Test
    fun `resetConversation clears saved conversation id for channel`() {
        val svc = mockk<AgentService>(relaxed = true)
        every { svc.engineFlow } returns MutableStateFlow(null)
        bridge.bind(svc)
        bridge.bindActiveSession("feishu", "ou_1")

        bridge.resetConversation("feishu")

        verify(exactly = 1) { config.setImChannelConversationId("feishu", null) }
        verify(exactly = 1) { svc.resetConversation() }
    }
}
