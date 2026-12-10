package ai.sillygirl.engine

import ai.sillygirl.db.SkillEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class LlmPromptsSkillsTest {

    private lateinit var previousLocale: Locale

    @Before
    fun setUp() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
    }

    @After
    fun tearDown() {
        Locale.setDefault(previousLocale)
    }

    @Test
    fun catalogListsSkillMetadataWithGuestPath() {
        val skill = SkillEntity(
            id = "web-search",
            name = "web & search",
            description = "Search the web",
            version = "1.0.0",
            createdAt = 0,
            updatedAt = 0
        )

        val prompt = LlmPrompts.skillsPrompt(listOf(skill), listOf("other-skill"))

        assertTrue(prompt.contains("<name>web &amp; search</name>"))
        assertTrue(prompt.contains("<description>Search the web</description>"))
        assertTrue(prompt.contains("/var/sillygirl/skills/web-search/SKILL.md"))
        assertTrue(prompt.contains("other-skill"))
    }

    @Test
    fun emptyCatalogProducesNoPromptFragment() {
        assertEquals("", LlmPrompts.skillsPrompt(emptyList()))
    }
}
