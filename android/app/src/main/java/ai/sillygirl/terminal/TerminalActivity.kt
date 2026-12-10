package ai.sillygirl.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import ai.sillygirl.BaseActivity
import ai.sillygirl.R
import ai.sillygirl.databinding.ActivityTerminalBinding
import ai.sillygirl.sandbox.AgentShellConsole
import ai.sillygirl.sandbox.RootfsManager
import ai.sillygirl.sandbox.Sandbox
import ai.sillygirl.sandbox.SandboxSettingsActivity
import ai.sillygirl.sandbox.TerminalSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Interactive terminal for the on-device Linux sandbox (Alpine + PRoot).
 * Ported from OpenMinis's TerminalScreen, rendered with a native View instead
 * of Compose.
 */
class TerminalActivity : BaseActivity() {

    companion object {
        /** Matches AgentShellConsole's history so buffered live lines survive boot. */
        private const val MIRROR_BUFFER_LIMIT = 400

        /** Fallback if the PTY never reports its startup clear. */
        private const val MIRROR_INIT_TIMEOUT_MS = 2_500L
    }

    private lateinit var binding: ActivityTerminalBinding
    private lateinit var session: TerminalSession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var cols = TerminalSession.DEFAULT_COLS
    private var rows = TerminalSession.DEFAULT_ROWS

    /**
     * Agent mirror lines that arrived before the terminal's startup `clear`
     * was drawn. Flushed by [showRecentAgentActivity].
     */
    private var agentMirrorReady = false
    private val pendingAgentEvents = ArrayList<AgentShellConsole.Event>()
    private var lastAgentSeq = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // First use: the user must choose the rootfs variant before the
        // sandbox is created, so route to the management screen.
        if (!RootfsManager.getInstance(this).isInstalled) {
            startActivity(Intent(this, SandboxSettingsActivity::class.java))
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityTerminalBinding.inflate(layoutInflater)
        setContentView(binding.root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(0, bars.top, 0, maxOf(bars.bottom, ime.bottom))
            insets
        }

        binding.btnBack.setOnClickListener { finish() }
        binding.btnClear.setOnClickListener {
            binding.terminalView.emulator.feed("\u001Bc".toByteArray())
            binding.terminalView.invalidate()
        }
        binding.btnCopy.setOnClickListener { copyAll() }

        val view = binding.terminalView
        view.onTap = { showKeyboard() }
        view.onResize = { c, r ->
            cols = c
            rows = r
            if (::session.isInitialized) session.setWindowSize(c, r)
        }
        view.emulator.onResponse = { bytes -> session.sendRawBytes(bytes) }

        setupAccessoryBar()

        session = TerminalSession(this)
        scope.launch {
            session.outputBytes.collect { bytes -> view.emulator.feed(bytes) }
        }
        session.start(
            sessionId = Sandbox.DEFAULT_SESSION,
            initialCols = cols,
            initialRows = rows,
            // Draw history only after the startup clear, or it is wiped.
            onInitialized = { scope.launch { showRecentAgentActivity() } },
        )
        startAgentMirror()
        // If the shell never boots far enough to run the startup clear, show
        // the history anyway rather than leaving the mirror permanently empty.
        scope.launch {
            delay(MIRROR_INIT_TIMEOUT_MS)
            showRecentAgentActivity()
        }

        binding.terminalInput.bind(
            onInput = { bytes -> session.sendRawBytes(bytes) },
            appCursorMode = { view.emulator.applicationCursorKeys },
        )
    }

    /**
     * Mirror the agent's sandbox commands into this screen.
     *
     * The agent runs in a separate pipe-backed shell, so its output would
     * otherwise never appear here. Events are buffered until the terminal's
     * startup `clear` has been drawn, then recent history and the buffer are
     * flushed together. Every event carries a sequence number, so the overlap
     * between [AgentShellConsole.snapshot] and the live flow is rendered
     * exactly once.
     */
    private fun startAgentMirror() {
        scope.launch {
            AgentShellConsole.events.collect { event ->
                if (agentMirrorReady) {
                    renderAgentEvent(event)
                } else {
                    if (pendingAgentEvents.size >= MIRROR_BUFFER_LIMIT) {
                        pendingAgentEvents.removeAt(0)
                    }
                    pendingAgentEvents.add(event)
                }
            }
        }
    }

    private fun showRecentAgentActivity() {
        if (agentMirrorReady) return
        agentMirrorReady = true
        for (event in AgentShellConsole.snapshot()) renderAgentEvent(event)
        for (event in pendingAgentEvents) renderAgentEvent(event)
        pendingAgentEvents.clear()
        if (lastAgentSeq > 0L) {
            // Separate replayed activity from the live prompt.
            binding.terminalView.emulator.feed("\r\n".toByteArray(Charsets.UTF_8))
        }
    }

    /** Main thread only; callers above run on [scope]. */
    private fun renderAgentEvent(event: AgentShellConsole.Event) {
        if (event.seq <= lastAgentSeq) return
        lastAgentSeq = event.seq
        binding.terminalView.emulator.feed(
            AgentMirrorRenderer.render(event).toByteArray(Charsets.UTF_8)
        )
    }

    private fun setupAccessoryBar() {
        val bar = binding.accessoryBar
        addKey(bar, "ESC") { session.sendRawBytes(byteArrayOf(0x1B)) }
        addKey(bar, "TAB") { session.sendRawBytes(byteArrayOf(0x09)) }
        addKey(bar, "CTRL-C") { session.sendInterrupt() }
        addKey(bar, "CTRL-D") { session.sendRawBytes(byteArrayOf(0x04)) }
        addKey(bar, "CTRL-Z") { session.sendRawBytes(byteArrayOf(0x1A)) }
        addKey(bar, "↑") {
            session.sendRawBytes(
                TerminalKeyMapper.arrow('A', binding.terminalView.emulator.applicationCursorKeys, false, false, false),
            )
        }
        addKey(bar, "↓") {
            session.sendRawBytes(
                TerminalKeyMapper.arrow('B', binding.terminalView.emulator.applicationCursorKeys, false, false, false),
            )
        }
        addKey(bar, "←") {
            session.sendRawBytes(
                TerminalKeyMapper.arrow('D', binding.terminalView.emulator.applicationCursorKeys, false, false, false),
            )
        }
        addKey(bar, "→") {
            session.sendRawBytes(
                TerminalKeyMapper.arrow('C', binding.terminalView.emulator.applicationCursorKeys, false, false, false),
            )
        }
        addKey(bar, "PASTE") { paste() }
        addKey(bar, "KEYBOARD") { showKeyboard() }
    }

    private fun addKey(bar: LinearLayout, label: String, onClick: () -> Unit) {
        val key = TextView(this).apply {
            text = label
            setTextColor(0xFFD4D4D4.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(28, 0, 28, 0)
            minWidth = 64.dp()
            setBackgroundResource(R.drawable.bg_terminal_key)
            setOnClickListener { onClick() }
        }
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.MATCH_PARENT,
        ).apply { marginStart = 6.dp(); marginEnd = 6.dp() }
        bar.addView(key, params)
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    private fun showKeyboard() {
        binding.terminalInput.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.showSoftInput(binding.terminalInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    private fun paste() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (!text.isNullOrEmpty()) session.sendText(text)
    }

    private fun copyAll() {
        val text = binding.terminalView.emulator.copyableText()
        if (text.isBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.sandbox_terminal_title), text))
        Toast.makeText(this, R.string.sandbox_copied, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        scope.cancel()
        if (::session.isInitialized) session.stop()
        super.onDestroy()
    }
}
