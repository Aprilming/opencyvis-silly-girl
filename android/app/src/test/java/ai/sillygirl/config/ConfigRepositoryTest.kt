package ai.sillygirl.config

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.*

/**
 * Tests for ConfigRepository using mocked SharedPreferences.
 */
class ConfigRepositoryTest {

    private lateinit var mockContext: Context
    private lateinit var mockAppContext: Context
    private lateinit var mockPrefs: SharedPreferences
    private lateinit var mockEditor: SharedPreferences.Editor

    // Store values in a map to simulate SharedPreferences
    private val prefsStore = mutableMapOf<String, Any?>()

    @Before
    fun setUp() {
        prefsStore.clear()

        mockEditor = mock {
            on { putString(any(), any()) } doAnswer { invocation ->
                prefsStore[invocation.getArgument(0)] = invocation.getArgument<String>(1)
                mockEditor
            }
            on { putInt(any(), any()) } doAnswer { invocation ->
                prefsStore[invocation.getArgument(0)] = invocation.getArgument<Int>(1)
                mockEditor
            }
            on { putBoolean(any(), any()) } doAnswer { invocation ->
                prefsStore[invocation.getArgument(0)] = invocation.getArgument<Boolean>(1)
                mockEditor
            }
            on { remove(any()) } doAnswer { invocation ->
                prefsStore.remove(invocation.getArgument(0))
                mockEditor
            }
            on { apply() } doAnswer { /* no-op */ }
            on { commit() } doReturn true
        }

        mockPrefs = mock {
            on { getString(any(), anyOrNull()) } doAnswer { invocation ->
                val key = invocation.getArgument<String>(0)
                val default = invocation.getArgument<String?>(1)
                prefsStore[key] as? String ?: default
            }
            on { getInt(any(), any()) } doAnswer { invocation ->
                val key = invocation.getArgument<String>(0)
                val default = invocation.getArgument<Int>(1)
                prefsStore[key] as? Int ?: default
            }
            on { getBoolean(any(), any()) } doAnswer { invocation ->
                val key = invocation.getArgument<String>(0)
                val default = invocation.getArgument<Boolean>(1)
                prefsStore[key] as? Boolean ?: default
            }
            on { edit() } doReturn mockEditor
        }

        mockAppContext = mock {
            on { getSharedPreferences(any(), any()) } doReturn mockPrefs
        }

        mockContext = mock {
            on { getSharedPreferences(any(), any()) } doReturn mockPrefs
            on { applicationContext } doReturn mockAppContext
        }
    }

    @Test
    fun `default apiKey is empty string`() {
        val repo = ConfigRepository(mockContext)
        assertEquals("", repo.apiKey)
    }

    @Test
    fun `default model is current OpenAI-compatible model`() {
        val repo = ConfigRepository(mockContext)
        assertEquals(ConfigRepository.DEFAULT_MODEL, repo.model)
        assertEquals("gpt-5.5", repo.model)
    }

    @Test
    fun `default baseUrl is correct`() {
        val repo = ConfigRepository(mockContext)
        assertEquals(ConfigRepository.DEFAULT_BASE_URL, repo.baseUrl)
        assertEquals("https://api.openai.com/v1", repo.baseUrl)
    }

    @Test
    fun `default maxSteps is 100`() {
        val repo = ConfigRepository(mockContext)
        assertEquals(ConfigRepository.DEFAULT_MAX_STEPS, repo.maxSteps)
        assertEquals(100, repo.maxSteps)
    }

    @Test
    fun `reasoning effort defaults to off`() {
        val repo = ConfigRepository(mockContext)
        assertEquals(ReasoningEffort.OFF, repo.reasoningEffort)
    }

    @Test
    fun `save and load reasoning effort`() {
        val repo = ConfigRepository(mockContext)
        repo.reasoningEffort = ReasoningEffort.HIGH
        assertEquals(ReasoningEffort.HIGH, repo.reasoningEffort)
        assertEquals("high", prefsStore["reasoning_effort"])
    }

    @Test
    fun `unknown stored reasoning effort falls back to off`() {
        prefsStore["reasoning_effort"] = "ultra"
        val repo = ConfigRepository(mockContext)
        assertEquals(ReasoningEffort.OFF, repo.reasoningEffort)
    }

    @Test
    fun `permission mode defaults to ask first`() {
        val repo = ConfigRepository(mockContext)
        assertEquals(PermissionMode.ASK, repo.permissionMode)
    }

    @Test
    fun `save and load permission mode`() {
        val repo = ConfigRepository(mockContext)
        repo.permissionMode = PermissionMode.AUTONOMOUS
        assertEquals(PermissionMode.AUTONOMOUS, repo.permissionMode)
        assertEquals("autonomous", prefsStore["permission_mode"])
    }

    @Test
    fun `unknown stored permission mode falls back to ask first`() {
        prefsStore["permission_mode"] = "god_mode"
        val repo = ConfigRepository(mockContext)
        assertEquals(PermissionMode.ASK, repo.permissionMode)
    }

    @Test
    fun `IM remote reasoning and permission inherit the global defaults`() {
        val repo = ConfigRepository(mockContext)
        assertNull(repo.imReasoningEffort)
        assertNull(repo.imPermissionMode)
    }

    @Test
    fun `unknown stored IM overrides fall back to inherit`() {
        prefsStore["im_reasoning_effort"] = "ultra"
        prefsStore["im_permission_mode"] = "god_mode"
        val repo = ConfigRepository(mockContext)
        assertNull(repo.imReasoningEffort)
        assertNull(repo.imPermissionMode)
    }

    @Test
    fun `save and load IM remote overrides`() {
        val repo = ConfigRepository(mockContext)
        repo.imReasoningEffort = ReasoningEffort.HIGH
        repo.imPermissionMode = PermissionMode.AUTONOMOUS
        assertEquals(ReasoningEffort.HIGH, repo.imReasoningEffort)
        assertEquals(PermissionMode.AUTONOMOUS, repo.imPermissionMode)
        assertEquals("high", prefsStore["im_reasoning_effort"])
        assertEquals("autonomous", prefsStore["im_permission_mode"])

        repo.imReasoningEffort = null
        repo.imPermissionMode = null
        assertNull(repo.imReasoningEffort)
        assertNull(repo.imPermissionMode)
        assertEquals(ConfigRepository.IM_INHERIT, prefsStore["im_reasoning_effort"])
        assertEquals(ConfigRepository.IM_INHERIT, prefsStore["im_permission_mode"])
    }

    @Test
    fun `default debugMode is false`() {
        val repo = ConfigRepository(mockContext)
        assertFalse(repo.debugMode)
    }

    @Test
    fun `chat screenshot marks default to off`() {
        val repo = ConfigRepository(mockContext)
        assertFalse(repo.imAnnotateStepScreenshots)
    }

    @Test
    fun `save and load chat screenshot marks`() {
        val repo = ConfigRepository(mockContext)
        repo.imAnnotateStepScreenshots = true
        assertTrue(repo.imAnnotateStepScreenshots)
        assertEquals(true, prefsStore["im_annotate_step_screenshots"])

        repo.imAnnotateStepScreenshots = false
        assertFalse(repo.imAnnotateStepScreenshots)
        assertEquals(false, prefsStore["im_annotate_step_screenshots"])
    }

    @Test
    fun `auto memory extraction is enabled by default`() {
        val repo = ConfigRepository(mockContext)
        assertTrue(repo.autoMemoryEnabled)
    }

    @Test
    fun `save and load autoMemoryEnabled`() {
        val repo = ConfigRepository(mockContext)
        repo.autoMemoryEnabled = false
        assertFalse(repo.autoMemoryEnabled)

        repo.autoMemoryEnabled = true
        assertTrue(repo.autoMemoryEnabled)
    }

    @Test
    fun `save and load apiKey`() {
        val repo = ConfigRepository(mockContext)
        repo.apiKey = "test-api-key-123"
        assertEquals("test-api-key-123", repo.apiKey)
    }

    @Test
    fun `save and load model`() {
        val repo = ConfigRepository(mockContext)
        repo.model = "custom-model-v2"
        assertEquals("custom-model-v2", repo.model)
    }

    @Test
    fun `save and load baseUrl`() {
        val repo = ConfigRepository(mockContext)
        repo.baseUrl = "https://custom.api.com/v1"
        assertEquals("https://custom.api.com/v1", repo.baseUrl)
    }

    @Test
    fun `save and load maxSteps`() {
        val repo = ConfigRepository(mockContext)
        repo.maxSteps = 10
        assertEquals(10, repo.maxSteps)
    }

    @Test
    fun `save and load debugMode`() {
        val repo = ConfigRepository(mockContext)
        repo.debugMode = true
        assertTrue(repo.debugMode)
    }

    @Test
    fun `overwriting a value replaces the old one`() {
        val repo = ConfigRepository(mockContext)
        repo.apiKey = "first-key"
        assertEquals("first-key", repo.apiKey)
        repo.apiKey = "second-key"
        assertEquals("second-key", repo.apiKey)
    }

    @Test
    fun `SharedPreferences is created with correct name`() {
        ConfigRepository(mockContext)
        verify(mockContext).getSharedPreferences(eq("sillygirl_config"), eq(Context.MODE_PRIVATE))
    }

    @Test
    fun `setting apiKey calls editor putString and apply`() {
        val repo = ConfigRepository(mockContext)
        repo.apiKey = "my-key"
        verify(mockEditor).putString(eq("api_key"), eq("my-key"))
        verify(mockEditor).apply()
    }

    @Test
    fun `setting maxSteps calls editor putString and apply`() {
        val repo = ConfigRepository(mockContext)
        repo.maxSteps = 20
        verify(mockEditor).putString(eq("max_steps"), eq("20"))
        verify(mockEditor).apply()
    }

    @Test
    fun `setting debugMode calls editor putBoolean and apply`() {
        val repo = ConfigRepository(mockContext)
        repo.debugMode = true
        verify(mockEditor).putBoolean(eq("debug_mode"), eq(true))
        verify(mockEditor).apply()
    }

    @Test
    fun `setting autoMemoryEnabled calls editor putBoolean and apply`() {
        val repo = ConfigRepository(mockContext)
        repo.autoMemoryEnabled = false
        verify(mockEditor).putBoolean(eq("auto_memory_enabled"), eq(false))
        verify(mockEditor).apply()
    }

    // ── isDefaultModelOrUrl ───────────────────────────────────────────────────

    @Test
    fun `isDefaultModelOrUrl returns true for each known default model`() {
        assertTrue(ConfigRepository.isDefaultModelOrUrl(ConfigRepository.DEFAULT_MODEL, ""))
        assertTrue(ConfigRepository.isDefaultModelOrUrl(ConfigRepository.DEFAULT_ANTHROPIC_MODEL, ""))
        assertTrue(ConfigRepository.isDefaultModelOrUrl(ConfigRepository.DEFAULT_OLLAMA_MODEL, ""))
        assertTrue(ConfigRepository.isDefaultModelOrUrl(ConfigRepository.DEFAULT_DEEPSEEK_MODEL, ""))
    }

    @Test
    fun `isDefaultModelOrUrl returns true for each known default base URL`() {
        assertTrue(ConfigRepository.isDefaultModelOrUrl("", ConfigRepository.DEFAULT_BASE_URL))
        assertTrue(ConfigRepository.isDefaultModelOrUrl("", ConfigRepository.DEFAULT_ANTHROPIC_BASE_URL))
        assertTrue(ConfigRepository.isDefaultModelOrUrl("", ConfigRepository.DEFAULT_OLLAMA_BASE_URL))
        assertTrue(ConfigRepository.isDefaultModelOrUrl("", ConfigRepository.DEFAULT_DEEPSEEK_BASE_URL))
    }

    @Test
    fun `isDefaultModelOrUrl returns false for custom model and url`() {
        assertFalse(ConfigRepository.isDefaultModelOrUrl("qwen3.6-plus", "https://custom.api.com/v1"))
    }

    @Test
    fun `isDefaultModelOrUrl returns false for empty strings`() {
        assertFalse(ConfigRepository.isDefaultModelOrUrl("", ""))
    }

    // ── Settings persistence regression (spinner race condition) ──────────────

    @Test
    fun `custom model is not classified as a default and survives provider change`() {
        // Regression: spinner onItemSelected used to reset the model to provider
        // defaults whenever the activity opened, overwriting user-set custom values.
        // isDefaultModelOrUrl returning false for a custom model means SettingsActivity
        // will NOT overwrite it when the provider spinner initialises.
        val customModel = "qwen3.6-plus"
        val customUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1/custom"
        assertFalse(ConfigRepository.isDefaultModelOrUrl(customModel, customUrl))

        val repo = ConfigRepository(mockContext)
        repo.model = customModel
        assertEquals(customModel, repo.model)
    }

    @Test
    fun `multiple properties can be set independently`() {
        val repo = ConfigRepository(mockContext)
        repo.apiKey = "key123"
        repo.model = "model-x"
        repo.baseUrl = "https://example.com"
        repo.maxSteps = 15

        assertEquals("key123", repo.apiKey)
        assertEquals("model-x", repo.model)
        assertEquals("https://example.com", repo.baseUrl)
        assertEquals(15, repo.maxSteps)
    }

    @Test
    fun `sub agent limits default to 1, 3 and 10`() {
        val repo = ConfigRepository(mockContext)
        assertEquals(SubAgentLimits.DEFAULT_MAX_DEPTH, repo.maxSubAgentDepth)
        assertEquals(SubAgentLimits.DEFAULT_MAX_PARALLEL, repo.maxParallelSubAgents)
        assertEquals(SubAgentLimits.DEFAULT_MAX_TOOL_CALLS_PER_TURN, repo.maxToolCallsPerTurn)
        assertEquals(10, repo.maxToolCallsPerTurn)
    }

    @Test
    fun `sub agent limits are clamped to their documented range`() {
        val repo = ConfigRepository(mockContext)

        repo.maxSubAgentDepth = 99
        assertEquals(SubAgentLimits.MAX_MAX_DEPTH, repo.maxSubAgentDepth)
        repo.maxSubAgentDepth = -1
        assertEquals(SubAgentLimits.MIN_MAX_DEPTH, repo.maxSubAgentDepth)

        repo.maxParallelSubAgents = 0
        assertEquals(SubAgentLimits.MIN_MAX_PARALLEL, repo.maxParallelSubAgents)
        repo.maxParallelSubAgents = 99
        assertEquals(SubAgentLimits.MAX_MAX_PARALLEL, repo.maxParallelSubAgents)

        repo.maxToolCallsPerTurn = 0
        assertEquals(SubAgentLimits.MIN_TOOL_CALLS_PER_TURN, repo.maxToolCallsPerTurn)
        repo.maxToolCallsPerTurn = 999
        assertEquals(SubAgentLimits.MAX_TOOL_CALLS_PER_TURN, repo.maxToolCallsPerTurn)
    }

    @Test
    fun `sub agent config always includes the built-in definition`() {
        val repo = ConfigRepository(mockContext)
        val config = repo.subAgentConfig()
        assertEquals(1, config.roster.size)
        assertEquals(SubAgentDefinition.BUILT_IN_ID, config.roster[0].id)
        assertEquals(repo.maxSubAgentDepth, config.maxDepth)
        assertEquals(repo.maxParallelSubAgents, config.maxParallel)
        assertEquals(repo.maxToolCallsPerTurn, config.maxToolCallsPerTurn)
    }

    @Test
    fun `fontSize defaults to system and normalizes invalid values`() {
        val repo = ConfigRepository(mockContext)
        assertEquals(ConfigRepository.FONT_SIZE_SYSTEM, repo.fontSize)

        repo.fontSize = ConfigRepository.FONT_SIZE_LARGE
        assertEquals(ConfigRepository.FONT_SIZE_LARGE, repo.fontSize)
        assertEquals(ConfigRepository.FONT_SIZE_LARGE, ConfigRepository.readFontSize(mockContext))

        repo.fontSize = "invalid"
        assertEquals(ConfigRepository.FONT_SIZE_SYSTEM, repo.fontSize)
    }

    @Test
    fun `fontScaleForPreset maps presets to expected scales`() {
        assertNull(ConfigRepository.fontScaleForPreset(ConfigRepository.FONT_SIZE_SYSTEM))
        assertEquals(0.85f, ConfigRepository.fontScaleForPreset(ConfigRepository.FONT_SIZE_SMALL))
        assertEquals(1.0f, ConfigRepository.fontScaleForPreset(ConfigRepository.FONT_SIZE_STANDARD))
        assertEquals(1.15f, ConfigRepository.fontScaleForPreset(ConfigRepository.FONT_SIZE_LARGE))
        assertEquals(1.3f, ConfigRepository.fontScaleForPreset(ConfigRepository.FONT_SIZE_XLARGE))
    }

    @Test
    fun `displayScale defaults to system and maps scale factors`() {
        val repo = ConfigRepository(mockContext)
        assertEquals(ConfigRepository.DISPLAY_SCALE_SYSTEM, repo.displayScale)

        repo.displayScale = ConfigRepository.DISPLAY_SCALE_COMPACT
        assertEquals(ConfigRepository.DISPLAY_SCALE_COMPACT, repo.displayScale)
        assertEquals(ConfigRepository.DISPLAY_SCALE_COMPACT, ConfigRepository.readDisplayScale(mockContext))

        repo.displayScale = "invalid"
        assertEquals(ConfigRepository.DISPLAY_SCALE_SYSTEM, repo.displayScale)

        assertNull(ConfigRepository.displayScaleFactorForPreset(ConfigRepository.DISPLAY_SCALE_SYSTEM))
        assertEquals(0.85f, ConfigRepository.displayScaleFactorForPreset(ConfigRepository.DISPLAY_SCALE_COMPACT))
        assertEquals(0.92f, ConfigRepository.displayScaleFactorForPreset(ConfigRepository.DISPLAY_SCALE_SMALL))
        assertEquals(1.0f, ConfigRepository.displayScaleFactorForPreset(ConfigRepository.DISPLAY_SCALE_STANDARD))
        assertEquals(1.1f, ConfigRepository.displayScaleFactorForPreset(ConfigRepository.DISPLAY_SCALE_LARGE))
        assertEquals(1.2f, ConfigRepository.displayScaleFactorForPreset(ConfigRepository.DISPLAY_SCALE_XLARGE))
    }

    @Test
    fun `autoStartOnBoot defaults to false and persists changes`() {
        val repo = ConfigRepository(mockContext)
        assertFalse(repo.autoStartOnBoot)

        repo.autoStartOnBoot = true
        assertTrue(repo.autoStartOnBoot)

        repo.autoStartOnBoot = false
        assertFalse(repo.autoStartOnBoot)
    }

    @Test
    fun `homeRecentConversationsCount defaults to 6, supports 0, and clamps bounds`() {
        val repo = ConfigRepository(mockContext)
        assertEquals(ConfigRepository.DEFAULT_HOME_RECENT_CONVERSATIONS_COUNT, repo.homeRecentConversationsCount)

        repo.homeRecentConversationsCount = 0
        assertEquals(0, repo.homeRecentConversationsCount)
        assertEquals("0", prefsStore["home_recent_conversations_count"])

        repo.homeRecentConversationsCount = 12
        assertEquals(12, repo.homeRecentConversationsCount)

        repo.homeRecentConversationsCount = -5
        assertEquals(ConfigRepository.MIN_HOME_RECENT_CONVERSATIONS_COUNT, repo.homeRecentConversationsCount)

        repo.homeRecentConversationsCount = 99
        assertEquals(ConfigRepository.MAX_HOME_RECENT_CONVERSATIONS_COUNT, repo.homeRecentConversationsCount)

        prefsStore["home_recent_conversations_count"] = "not-a-number"
        assertEquals(ConfigRepository.DEFAULT_HOME_RECENT_CONVERSATIONS_COUNT, repo.homeRecentConversationsCount)
    }
}
