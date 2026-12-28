package ai.sillygirl.ui

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.text.format.DateUtils
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import ai.sillygirl.BaseActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ai.sillygirl.AgentService
import ai.sillygirl.R
import ai.sillygirl.config.ConfigRepository
import ai.sillygirl.db.ChatHistoryRepository
import ai.sillygirl.engine.AgentState
import ai.sillygirl.llm.DeepSeekBalanceClient
import ai.sillygirl.llm.GlmQuotaClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ConversationDetailActivity : BaseActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var historyRepo: ChatHistoryRepository
    private lateinit var config: ConfigRepository
    private lateinit var titleView: TextView
    private lateinit var balanceView: TextView
    private var conversationTitle: String = ""
    /** Formatted DeepSeek balance (e.g. "余额 ¥12.34") or empty when unavailable. */
    private var balanceSuffix: String = ""
    private var balanceRequestKey: String = ""
    private var balanceJob: Job? = null
    private var conversationId: Long = -1
    private var conversationStatus: String = ""

    // AgentService binding for active conversations
    private var agentService: AgentService? = null
    private var bound = false
    private var stateJob: Job? = null
    private var stepJob: Job? = null
    private var screenshotJob: Job? = null

    // Active controls
    private lateinit var activeControls: LinearLayout
    private lateinit var activeActionButtons: LinearLayout
    private lateinit var editActiveInput: EditText
    private lateinit var btnActiveSend: Button
    private lateinit var btnActiveView: Button
    private lateinit var btnActiveStop: Button
    private lateinit var chatAdapter: ChatAdapter

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            agentService = (binder as? AgentService.AgentBinder)?.getService()
            bound = true
            setupActiveControls()
            observeActiveState()
            observeActiveSteps()
            observeActiveScreenshots()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            agentService = null
            bound = false
            stateJob?.cancel()
            stepJob?.cancel()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_conversation_detail)

        historyRepo = ChatHistoryRepository(this)
        config = ConfigRepository(this)
        conversationId = intent.getLongExtra("conversation_id", -1)
        val title = intent.getStringExtra("conversation_title") ?: ""
        conversationTitle = title
        conversationStatus = intent.getStringExtra("conversation_status") ?: ""
        val createdAt = intent.getLongExtra("conversation_created_at", 0)

        titleView = findViewById(R.id.text_title)
        applyTitle()
        titleView.apply {
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.metrics_cd_open)
            setOnClickListener {
                startActivity(
                    Intent(this@ConversationDetailActivity, ContextInspectorActivity::class.java).apply {
                        putExtra(ContextInspectorActivity.EXTRA_CONVERSATION_ID, conversationId)
                        putExtra(ContextInspectorActivity.EXTRA_MODEL, config.model)
                    }
                )
            }
        }
        balanceView = findViewById(R.id.text_balance)
        balanceView.setOnClickListener {
            startActivity(Intent(this@ConversationDetailActivity, UsageStatsActivity::class.java))
        }
        applyBalanceLabel()
        findViewById<TextView>(R.id.text_subtitle).text = buildSubtitle(createdAt, conversationStatus)
        findViewById<Button>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<Button>(R.id.btn_delete).setOnClickListener { confirmDelete() }
        findViewById<Button>(R.id.btn_continue).setOnClickListener {
            startActivity(Intent(this, ControlPanelActivity::class.java).apply {
                putExtra(ControlPanelActivity.EXTRA_OPEN_CONVERSATION_ID, conversationId)
                putExtra(ControlPanelActivity.EXTRA_OPEN_CONVERSATION_TITLE, title)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
            finish()
        }

        // Chat messages
        chatAdapter = ChatAdapter(onOptionSelected = { option -> submitAnswer(option) })
        findViewById<RecyclerView>(R.id.recycler_messages).apply {
            layoutManager = LinearLayoutManager(this@ConversationDetailActivity)
            adapter = chatAdapter
        }
        findViewById<ConversationProgressRail>(R.id.conversation_progress_rail).attach(
            findViewById(R.id.recycler_messages)
        ) {
            chatAdapter.turnMarkers().map { marker ->
                ConversationProgressRail.Marker(marker.position, marker.preview)
            }
        }

        // Active controls
        activeControls = findViewById(R.id.active_controls)
        activeActionButtons = findViewById(R.id.active_action_buttons)
        editActiveInput = findViewById(R.id.edit_active_input)
        btnActiveSend = findViewById(R.id.btn_active_send)
        btnActiveView = findViewById(R.id.btn_active_view)
        btnActiveStop = findViewById(R.id.btn_active_stop)

        // Load messages
        scope.launch {
            val messages = historyRepo.getMessages(conversationId)
            messages.forEach { entity ->
                val type = try { MessageType.valueOf(entity.type) } catch (_: Exception) { MessageType.SYSTEM }
                chatAdapter.addMessage(
                    ChatMessage(type, entity.text, entity.timestamp, imagePath = entity.imagePath)
                )
            }
        }

        // Bind to AgentService for running conversations to show controls
        if (conversationStatus == "running") {
            tryBindAgentService()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshBalance()
    }

    private fun applyTitle() {
        titleView.text = conversationTitle
    }

    private fun applyBalanceLabel() {
        if (!::balanceView.isInitialized) return
        balanceView.text = balanceSuffix.ifEmpty { getString(R.string.usage_entry_label) }
    }

    /**
     * Shows the DeepSeek balance or GLM Coding Plan quota in the usage entry
     * when the active endpoint is official; otherwise shows the compact Usage
     * label.
     */
    private fun refreshBalance() {
        balanceJob?.cancel()
        val baseUrl = config.baseUrl
        val apiKey = config.apiKey
        val requestKey = "$baseUrl|$apiKey"
        if (requestKey != balanceRequestKey) {
            balanceRequestKey = requestKey
            if (balanceSuffix.isNotEmpty()) {
                balanceSuffix = ""
                applyBalanceLabel()
            }
        }
        val isDeepSeek = DeepSeekBalanceClient.isOfficialEndpoint(baseUrl)
        val isGlm = GlmQuotaClient.isOfficialEndpoint(baseUrl)
        if ((!isDeepSeek && !isGlm) || apiKey.isBlank()) {
            if (balanceSuffix.isNotEmpty()) {
                balanceSuffix = ""
                applyBalanceLabel()
            }
            return
        }
        balanceJob = scope.launch {
            val suffix = if (isDeepSeek) {
                val balance = DeepSeekBalanceClient.fetch(apiKey, baseUrl)
                balance?.let {
                    getString(R.string.account_balance_suffix, it.display())
                }.orEmpty()
            } else {
                val quota = GlmQuotaClient.fetch(apiKey, baseUrl)
                val remaining = quota?.remainingPercentage
                if (remaining != null) getString(R.string.glm_quota_suffix, remaining) else ""
            }
            if (isFinishing || isDestroyed) return@launch
            balanceSuffix = suffix
            applyBalanceLabel()
        }
    }

    private fun tryBindAgentService() {
        bindService(
            Intent(this, AgentService::class.java),
            connection,
            Context.BIND_AUTO_CREATE
        )
    }

    private fun setupActiveControls() {
        val svc = agentService ?: return
        activeControls.visibility = View.VISIBLE
        activeActionButtons.visibility = View.VISIBLE

        btnActiveSend.setOnClickListener {
            val text = editActiveInput.text.toString().trim()
            if (text.isEmpty()) return@setOnClickListener
            val state = svc.stateFlow?.value
            when (state) {
                is AgentState.WaitingForUser -> submitAnswer(text)
                is AgentState.Running, is AgentState.Paused, is AgentState.WaitingForHandoff -> {
                    chatAdapter.addMessage(ChatMessage(MessageType.USER_SUPPLEMENT, text))
                    svc.submitUserSupplement(text)
                }
                else -> {
                    chatAdapter.addMessage(ChatMessage(MessageType.USER_INPUT, text))
                    svc.startAgent(text)
                }
            }
            editActiveInput.text.clear()
            scrollChatToBottom()
        }

        btnActiveView.setOnClickListener {
            val state = svc.stateFlow?.value
            if (state is AgentState.Paused) {
                svc.resumeAgent()
            } else {
                svc.enterViewMode()
            }
        }

        btnActiveStop.setOnClickListener {
            svc.stopAgent()
            activeActionButtons.visibility = View.GONE
            chatAdapter.addMessage(ChatMessage(MessageType.SYSTEM, "Agent stopped"))
            scrollChatToBottom()
        }
    }

    private fun submitAnswer(text: String) {
        val svc = agentService ?: return
        if (svc.stateFlow?.value !is AgentState.WaitingForUser) return
        chatAdapter.markAllQuestionsAnswered()
        chatAdapter.addMessage(ChatMessage(MessageType.USER_ANSWER, text))
        svc.submitUserResponse(text)
        editActiveInput.text.clear()
        scrollChatToBottom()
    }

    private fun observeActiveState() {
        stateJob?.cancel()
        val svc = agentService ?: return
        val flow = svc.stateFlow ?: return
        stateJob = scope.launch {
            flow.collect { state ->
                val isThisConversation = svc.currentConversationId == conversationId
                if (!isThisConversation) {
                    // This conversation is no longer the active one — show read-only
                    activeControls.visibility = View.GONE
                    return@collect
                }
                when (state) {
                    is AgentState.Idle -> {
                        activeActionButtons.visibility = View.GONE
                        val hasVd = svc.getVirtualDisplayManager()?.isCreated == true
                        if (hasVd) {
                            btnActiveView.text = "View"
                            activeActionButtons.visibility = View.VISIBLE
                        }
                        editActiveInput.hint = "Ask me anything..."
                        editActiveInput.isEnabled = true
                    }
                    is AgentState.Running -> {
                        activeActionButtons.visibility = View.VISIBLE
                        btnActiveView.text = "View"
                        editActiveInput.hint = "Add info..."
                        editActiveInput.isEnabled = true
                    }
                    is AgentState.WaitingForUser -> {
                        activeActionButtons.visibility = View.VISIBLE
                        chatAdapter.addMessage(
                            ChatMessage(
                                MessageType.AGENT_QUESTION,
                                state.question,
                                options = state.options,
                                questions = state.questions
                            )
                        )
                        editActiveInput.hint = "Your answer..."
                        editActiveInput.isEnabled = true
                        scrollChatToBottom()
                    }
                    is AgentState.WaitingForHandoff -> {
                        activeActionButtons.visibility = View.VISIBLE
                        editActiveInput.hint = "Waiting for handoff..."
                        editActiveInput.isEnabled = true
                    }
                    is AgentState.Paused -> {
                        activeActionButtons.visibility = View.VISIBLE
                        btnActiveView.text = "Resume"
                    }
                    is AgentState.Error -> {
                        activeActionButtons.visibility = View.GONE
                        chatAdapter.addMessage(ChatMessage(MessageType.AGENT_RESULT, "Error: ${state.message}"))
                        scrollChatToBottom()
                    }
                    null -> {
                        activeControls.visibility = View.GONE
                    }
                }
            }
        }
    }

    /**
     * Mirror the live tool-call feed from the main chat. Without this, a
     * running conversation opened from history would only show its user and
     * final-result rows while the agent works.
     */
    private fun observeActiveSteps() {
        stepJob?.cancel()
        val svc = agentService ?: return
        val flow = svc.stepResultFlow ?: return
        stepJob = scope.launch {
            flow.collect { result ->
                if (svc.currentConversationId != conversationId) return@collect
                if (!result.completed) {
                    chatAdapter.addToolCall(
                        ChatMessage(
                            MessageType.AGENT_TOOL,
                            ToolCallPayload.encode(result)
                        )
                    )
                } else {
                    val summary = when (result.actionType) {
                        "finish" -> result.thought.trim().ifEmpty { "✅ ${getString(R.string.notif_task_completed)}" }
                        "fail" -> "❌ ${
                            getString(
                                R.string.task_failed,
                                result.detail.removePrefix("Task failed: ")
                            )
                        }"
                        "max_steps" -> "⚠️ ${getString(R.string.task_max_steps, result.step)}"
                        "error" -> "❌ ${getString(R.string.task_error, result.detail)}"
                        else -> "✅ ${getString(R.string.task_complete_step, result.step)}"
                    }
                    chatAdapter.addMessage(ChatMessage(MessageType.AGENT_RESULT, summary))
                }
                scrollChatToBottom()
            }
        }
    }

    /** Live step frames for a running conversation opened from history. */
    private fun observeActiveScreenshots() {
        screenshotJob?.cancel()
        val svc = agentService ?: return
        screenshotJob = scope.launch {
            svc.stepScreenshotFlow.collect { saved ->
                if (saved.conversationId != conversationId) return@collect
                chatAdapter.addInlineMessage(
                    ChatMessage(MessageType.AGENT_SCREENSHOT, "", imagePath = saved.path)
                )
                scrollChatToBottom()
            }
        }
    }

    override fun onDestroy() {
        stateJob?.cancel()
        stepJob?.cancel()
        screenshotJob?.cancel()
        balanceJob?.cancel()
        if (bound) {
            unbindService(connection)
            bound = false
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun buildSubtitle(createdAt: Long, status: String): String {
        val time = DateUtils.getRelativeTimeSpanString(
            createdAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
        )
        val statusLabel = when (status) {
            "completed" -> "Completed"
            "failed" -> "Failed"
            "stopped" -> "Stopped"
            "running" -> "Running"
            else -> status
        }
        return "$time · $statusLabel"
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle("Delete this conversation?")
            .setPositiveButton("Delete") { _, _ ->
                scope.launch {
                    historyRepo.deleteConversation(conversationId)
                    finish()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun scrollChatToBottom() {
        val recycler = findViewById<RecyclerView>(R.id.recycler_messages)
        recycler.post {
            val count = chatAdapter.itemCount
            if (count > 0) recycler.smoothScrollToPosition(count - 1)
        }
    }
}
