package ai.sillygirl.config

import ai.sillygirl.engine.SlashCommands
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AiModelCommandHandlerTest {

    private lateinit var repo: ProfileRepository
    private lateinit var handler: AiModelCommandHandler

    private val deepSeek = ProviderProfile(
        name = "DeepSeek",
        provider = ConfigRepository.PROVIDER_DEEPSEEK,
        apiKey = "",
        model = "deepseek-chat",
        baseUrl = ConfigRepository.DEFAULT_DEEPSEEK_BASE_URL,
    )
    private val glm = ProviderProfile(
        name = "GLM",
        provider = ConfigRepository.PROVIDER_GLM,
        apiKey = "",
        model = "glm-4.5",
        baseUrl = ConfigRepository.DEFAULT_GLM_BASE_URL,
    )
    private val ollama = ProviderProfile(
        name = "ollama",
        provider = ConfigRepository.PROVIDER_OLLAMA,
        apiKey = "",
        model = "gemma4:26b",
        baseUrl = ConfigRepository.DEFAULT_OLLAMA_BASE_URL,
    )

    @Before
    fun setUp() {
        repo = mockk(relaxed = true)
        every { repo.ensureMigrated() } just Runs
        every { repo.listProfiles() } returns listOf(deepSeek, glm, ollama)
        every { repo.activeProfileName() } returns "DeepSeek"
        every { repo.switchTo(any()) } returns true
        handler = AiModelCommandHandler(repo)
    }

    @Test
    fun `list marks active profile and appends usage hint`() {
        val result = handler.execute("")

        assertTrue(result is AiModelCommandHandler.Result.Listed)
        val text = result.text
        assertTrue(text.contains("* DeepSeek (deepseek-chat)"))
        assertTrue(text.contains("  GLM (glm-4.5)"))
        assertTrue(text.contains("  ollama (gemma4:26b)"))
        assertTrue(text.contains("/ai <name or model>"))
        verify(exactly = 1) { repo.ensureMigrated() }
        verify(exactly = 0) { repo.switchTo(any()) }
    }

    @Test
    fun `exact profile name switches case-insensitively and trims whitespace`() {
        val result = handler.execute("  glm  ")

        assertTrue(result is AiModelCommandHandler.Result.Switched)
        val switched = result as AiModelCommandHandler.Result.Switched
        assertEquals("GLM", switched.profile.name)
        assertTrue(switched.text.contains("GLM"))
        assertTrue(switched.text.contains("glm-4.5"))
        verify(exactly = 1) { repo.switchTo("GLM") }
    }

    @Test
    fun `exact model name switches when unique`() {
        val result = handler.execute("deepseek-chat")

        assertTrue(result is AiModelCommandHandler.Result.Switched)
        assertEquals("DeepSeek", (result as AiModelCommandHandler.Result.Switched).profile.name)
        verify(exactly = 1) { repo.switchTo("DeepSeek") }
    }

    @Test
    fun `exact profile name wins when it also matches another profile model`() {
        val named = ProviderProfile(
            name = "shared-model",
            provider = ConfigRepository.PROVIDER_OPENAI,
            apiKey = "",
            model = "other",
            baseUrl = ConfigRepository.DEFAULT_BASE_URL,
        )
        val other = ProviderProfile(
            name = "Other",
            provider = ConfigRepository.PROVIDER_OPENAI,
            apiKey = "",
            model = "shared-model",
            baseUrl = ConfigRepository.DEFAULT_BASE_URL,
        )
        every { repo.listProfiles() } returns listOf(named, other)

        val result = handler.execute("shared-model")

        assertTrue(result is AiModelCommandHandler.Result.Switched)
        assertEquals("shared-model", (result as AiModelCommandHandler.Result.Switched).profile.name)
        verify(exactly = 1) { repo.switchTo("shared-model") }
    }

    @Test
    fun `shared model name across profiles reports ambiguity without switching`() {
        val second = deepSeek.copy(name = "DeepSeek Work")
        every { repo.listProfiles() } returns listOf(deepSeek, second, glm)

        val result = handler.execute("deepseek-chat")

        assertTrue(result is AiModelCommandHandler.Result.Ambiguous)
        val ambiguous = result as AiModelCommandHandler.Result.Ambiguous
        assertEquals(listOf("DeepSeek", "DeepSeek Work"), ambiguous.candidates.map { it.name })
        assertTrue(ambiguous.text.contains("DeepSeek"))
        assertTrue(ambiguous.text.contains("DeepSeek Work"))
        verify(exactly = 0) { repo.switchTo(any()) }
    }

    @Test
    fun `unique prefix switches profile`() {
        val result = handler.execute("oll")

        assertTrue(result is AiModelCommandHandler.Result.Switched)
        assertEquals("ollama", (result as AiModelCommandHandler.Result.Switched).profile.name)
        verify(exactly = 1) { repo.switchTo("ollama") }
    }

    @Test
    fun `ambiguous prefix lists candidates without switching`() {
        val second = glm.copy(name = "GLM Work")
        every { repo.listProfiles() } returns listOf(deepSeek, glm, second)

        val result = handler.execute("gl")

        assertTrue(result is AiModelCommandHandler.Result.Ambiguous)
        val names = (result as AiModelCommandHandler.Result.Ambiguous).candidates.map { it.name }
        assertEquals(listOf("GLM", "GLM Work"), names)
        verify(exactly = 0) { repo.switchTo(any()) }
    }

    @Test
    fun `unique substring switches when no prefix matches`() {
        val result = handler.execute("seek")

        assertTrue(result is AiModelCommandHandler.Result.Switched)
        assertEquals("DeepSeek", (result as AiModelCommandHandler.Result.Switched).profile.name)
        verify(exactly = 1) { repo.switchTo("DeepSeek") }
    }

    @Test
    fun `not found lists available profiles without switching`() {
        val result = handler.execute("missing-model")

        assertTrue(result is AiModelCommandHandler.Result.NotFound)
        val text = result.text
        assertTrue(text.contains("missing-model"))
        assertTrue(text.contains("DeepSeek (deepseek-chat)"))
        assertTrue(text.contains("GLM (glm-4.5)"))
        verify(exactly = 0) { repo.switchTo(any()) }
    }

    @Test
    fun `switch failure reports error`() {
        every { repo.switchTo("GLM") } returns false

        val result = handler.execute("GLM")

        assertTrue(result is AiModelCommandHandler.Result.NotFound)
        assertTrue(result.text.contains("GLM"))
    }

    @Test
    fun `slash command parsing splits ai token and rest`() {
        val bare = SlashCommands.parse("/ai")!!
        assertEquals("ai", bare.token)
        assertEquals("", bare.rest)

        val withArg = SlashCommands.parse("/ai GLM")!!
        assertEquals("ai", withArg.token)
        assertEquals("GLM", withArg.rest)

        val result = handler.execute(withArg.rest)
        assertTrue(result is AiModelCommandHandler.Result.Switched)
        assertEquals("GLM", (result as AiModelCommandHandler.Result.Switched).profile.name)
        verify(exactly = 1) { repo.switchTo("GLM") }
    }

    @Test
    fun `no profiles returns friendly message`() {
        every { repo.listProfiles() } returns emptyList()

        val listed = handler.execute("")
        assertTrue(listed is AiModelCommandHandler.Result.Listed)
        assertTrue(listed.text.contains("No AI profiles"))

        val missing = handler.execute("GLM")
        assertTrue(missing is AiModelCommandHandler.Result.NotFound)
    }
}
