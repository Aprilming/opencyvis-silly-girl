package ai.sillygirl.remoteim

import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.engine.AgentState
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ImSessionRouterTest {

    private lateinit var agent: ImAgentBridge
    private lateinit var manager: ImChannelManager
    private lateinit var config: ConfigRepository
    private lateinit var pairingManager: ImPairingManager
    private lateinit var stringProvider: ImStringProvider
    private lateinit var router: ImSessionRouter
    private lateinit var fakeChannel: FakeImChannel

    @Before
    fun setup() {
        agent = mockk(relaxed = true)
        manager = mockk(relaxed = true)
        config = mockk(relaxed = true)
        pairingManager = mockk(relaxed = true)
        stringProvider = mockk(relaxed = true)

        every { config.telegramAllowedChatId } returns "12345"
        every { config.feishuAllowedOpenId } returns "ou_abc"
        every { agent.state } returns MutableStateFlow(AgentState.Idle("idle"))
        every { pairingManager.isPaired(any()) } returns true
        every { pairingManager.isLockedOut(any(), any()) } returns false
        every { stringProvider.stopped() } returns "已停止"
        every { stringProvider.busy() } returns "Agent 忙"
        every { stringProvider.pairSuccess() } returns "配对成功"
        every { stringProvider.pairExpired() } returns "配对码已过期"
        every { stringProvider.pairWrongCode() } returns "配对码无效"
        every { stringProvider.pairLockedOut() } returns "尝试次数过多"
        every { stringProvider.pairHint() } returns "请发送 /pair <配对码>"
        every { stringProvider.unpairSuccess() } returns "已解绑"
        every { stringProvider.alreadyPaired() } returns "已配对"
        every { stringProvider.groupRejected() } returns "暂不支持群聊"

        router = ImSessionRouter(agent, manager, config, pairingManager, stringProvider)
        fakeChannel = FakeImChannel("telegram")
    }

    @Test
    fun `status command returns agent status`() = runTest {
        every { agent.statusText() } returns "空闲"
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/status"))

        coVerify { manager.sendText("telegram", "999", "空闲") }
    }

    @Test
    fun `stop command stops agent`() = runTest {
        every { agent.stop() } just Runs
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/stop"))

        verify { agent.stop() }
        coVerify { manager.sendText("telegram", "999", "已停止") }
    }

    @Test
    fun `new command resets conversation`() = runTest {
        every { agent.isBusy() } returns false
        every { agent.resetConversation(any()) } just Runs
        every { stringProvider.newSession() } returns "已开始新会话"
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/new"))

        verify { agent.resetConversation("telegram") }
        coVerify { manager.sendText("telegram", "999", "已开始新会话") }
    }

    @Test
    fun `new command stops active task and starts a new session while agent is busy`() = runTest {
        every { agent.isBusy() } returns true
        every { agent.stop() } just Runs
        every { agent.resetConversation(any()) } just Runs
        every { stringProvider.newSession() } returns "已开始新会话"
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/new"))

        verifyOrder {
            agent.stop()
            agent.resetConversation("telegram")
        }
        coVerify { manager.sendText("telegram", "999", "已开始新会话") }
    }

    @Test
    fun `unpaired user gets pairing hint on first message`() = runTest {
        every { pairingManager.isPaired("telegram") } returns false
        every { config.telegramAllowedChatId } returns ""
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("hello", senderId = "99999"))

        coVerify { manager.sendText("telegram", "999", "请发送 /pair <配对码>") }
    }

    @Test
    fun `rejects when agent is running`() = runTest {
        every { agent.state } returns MutableStateFlow(AgentState.Running(step = 1, thought = "thinking"))
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("do something"))

        coVerify { manager.sendText("telegram", "999", match { it.contains("忙") }) }
    }

    @Test
    fun `normal command starts task`() = runTest {
        every { agent.bindActiveSession(any(), any()) } just Runs
        coEvery { agent.startTask(any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("打开设置"))

        verify { agent.bindActiveSession("telegram", "999") }
        coVerify { agent.startTask("打开设置") }
    }

    @Test
    fun `slash skill command starts task`() = runTest {
        every { agent.bindActiveSession(any(), any()) } just Runs
        coEvery { agent.startTask(any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/business-search 查一下股东"))

        verify { agent.bindActiveSession("telegram", "999") }
        coVerify { agent.startTask("/business-search 查一下股东") }
    }

    @Test
    fun `unknown slash command falls through to agent`() = runTest {
        every { agent.bindActiveSession(any(), any()) } just Runs
        coEvery { agent.startTask(any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/unknown"))

        coVerify { agent.startTask("/unknown") }
    }

    @Test
    fun `command with @BotName suffix is normalized`() = runTest {
        every { agent.statusText() } returns "ok"
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/status@MyBot"))

        coVerify { manager.sendText("telegram", "999", "ok") }
    }

    @Test
    fun `pair with valid code succeeds`() = runTest {
        every { pairingManager.isPaired("telegram") } returns false
        every { pairingManager.attemptPairing("telegram", "12345", "847293") } returns PairingResult.SUCCESS
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/pair 847293"))

        coVerify { manager.sendText("telegram", "999", "配对成功") }
    }

    @Test
    fun `pair with wrong code is rejected`() = runTest {
        every { pairingManager.isPaired("telegram") } returns false
        every { pairingManager.attemptPairing("telegram", "12345", "000000") } returns PairingResult.WRONG_CODE
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/pair 000000"))

        coVerify { manager.sendText("telegram", "999", "配对码无效") }
    }

    @Test
    fun `pair with expired code is rejected`() = runTest {
        every { pairingManager.isPaired("telegram") } returns false
        every { pairingManager.attemptPairing("telegram", "12345", "847293") } returns PairingResult.EXPIRED
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/pair 847293"))

        coVerify { manager.sendText("telegram", "999", "配对码已过期") }
    }

    @Test
    fun `pair when locked out is rejected`() = runTest {
        every { pairingManager.isLockedOut("telegram", "12345") } returns true
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/pair 847293"))

        coVerify { manager.sendText("telegram", "999", "尝试次数过多") }
    }

    @Test
    fun `unpair clears whitelist`() = runTest {
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/unpair"))

        verify { pairingManager.unpair("telegram") }
        coVerify { manager.sendText("telegram", "999", "已解绑") }
    }

    @Test
    fun `qq whitelisted sender starts task`() = runTest {
        every { config.qqAllowedOpenId } returns "qq_user"
        every { agent.bindActiveSession(any(), any()) } just Runs
        coEvery { agent.startTask(any()) } just Runs

        router.onInbound(
            FakeImChannel("qq"),
            ImInboundMessage(
                channel = "qq",
                chatId = "qq_user",
                senderId = "qq_user",
                text = "打开设置"
            )
        )

        verify { agent.bindActiveSession("qq", "qq_user") }
        coVerify { agent.startTask("打开设置") }
    }

    @Test
    fun `unpaired qq sender gets pairing hint`() = runTest {
        every { config.qqAllowedOpenId } returns ""
        coEvery { manager.sendText(any(), any(), any(), any()) } just Runs

        router.onInbound(
            FakeImChannel("qq"),
            ImInboundMessage(
                channel = "qq",
                chatId = "qq_user",
                senderId = "qq_user",
                text = "打开设置"
            )
        )

        coVerify { manager.sendText("qq", "qq_user", "请发送 /pair <配对码>", any()) }
        coVerify(exactly = 0) { agent.startTask(any()) }
    }

    @Test
    fun `unpaired qq sender can pair with code`() = runTest {
        every { config.qqAllowedOpenId } returns ""
        every { pairingManager.isLockedOut("qq", "qq_user") } returns false
        every { pairingManager.isPaired("qq") } returns false
        every { pairingManager.attemptPairing("qq", "qq_user", "847293") } returns PairingResult.SUCCESS
        coEvery { manager.sendText(any(), any(), any(), any()) } just Runs

        router.onInbound(
            FakeImChannel("qq"),
            ImInboundMessage(
                channel = "qq",
                chatId = "qq_user",
                senderId = "qq_user",
                text = "/pair 847293"
            )
        )

        coVerify { manager.sendText("qq", "qq_user", "配对成功", any()) }
    }

    @Test
    fun `group message is rejected`() = runTest {
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/pair 847293", chatType = "group"))

        coVerify { manager.sendText("telegram", "999", "暂不支持群聊") }
    }

    @Test
    fun `acp command bypasses local agent and returns raw acp output`() = runTest {
        var capturedPrompt: String? = null
        val acpRouter = ImSessionRouter(
            agent,
            manager,
            config,
            pairingManager,
            stringProvider,
            acpRunner = { prompt ->
                capturedPrompt = prompt
                "RAW_ACP_REPLY"
            },
        )
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        acpRouter.onInbound(fakeChannel, makeMsg("/acp check server status"))

        assert(capturedPrompt == "check server status")
        coVerify { manager.sendText("telegram", "999", "RAW_ACP_REPLY") }
        coVerify(exactly = 0) { agent.startTask(any()) }
    }

    @Test
    fun `acp command without arguments returns usage without calling agent`() = runTest {
        every { stringProvider.acpUsage() } returns "用法：/acp <内容>"
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/acp"))

        coVerify { manager.sendText("telegram", "999", "用法：/acp <内容>") }
        coVerify(exactly = 0) { agent.startTask(any()) }
    }

    @Test
    fun `help command returns help text including skills without calling agent`() = runTest {
        val helpRouter = ImSessionRouter(
            agent,
            manager,
            config,
            pairingManager,
            stringProvider,
            helpProvider = { "### 内置命令\n- `/help`\n\n### 技能命令\n- `/weather` — 天气" },
        )
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        helpRouter.onInbound(fakeChannel, makeMsg("/help"))

        coVerify {
            manager.sendText(
                "telegram",
                "999",
                "### 内置命令\n- `/help`\n\n### 技能命令\n- `/weather` — 天气",
            )
        }
        coVerify(exactly = 0) { agent.startTask(any()) }
    }

    @Test
    fun `ai command routes rest to handler and returns reply`() = runTest {
        var capturedRest: String? = null
        val aiRouter = ImSessionRouter(
            agent,
            manager,
            config,
            pairingManager,
            stringProvider,
            aiRunner = { rest ->
                capturedRest = rest
                if (rest.isBlank()) "LIST" else "SWITCHED:$rest"
            },
        )
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        aiRouter.onInbound(fakeChannel, makeMsg("/ai"))
        assertEquals("", capturedRest)
        coVerify { manager.sendText("telegram", "999", "LIST") }

        aiRouter.onInbound(fakeChannel, makeMsg("/ai GLM"))
        assertEquals("GLM", capturedRest)
        coVerify { manager.sendText("telegram", "999", "SWITCHED:GLM") }
        coVerify(exactly = 0) { agent.startTask(any()) }
    }

    @Test
    fun `ai command without runner reports unavailable without calling agent`() = runTest {
        every { stringProvider.aiNotConfigured() } returns "AI 不可用"
        coEvery { manager.sendText(any(), any(), any()) } just Runs

        router.onInbound(fakeChannel, makeMsg("/ai GLM"))

        coVerify { manager.sendText("telegram", "999", "AI 不可用") }
        coVerify(exactly = 0) { agent.startTask(any()) }
    }

    private fun makeMsg(
        text: String,
        senderId: String = "12345",
        chatType: String = "private"
    ) = ImInboundMessage(
        channel = "telegram",
        chatId = "999",
        senderId = senderId,
        text = text,
        chatType = chatType
    )
}
