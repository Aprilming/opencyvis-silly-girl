package ai.sillygirl.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SkillParserTest {

    @Test
    fun parsesNameDescriptionVersionAndBody() {
        val parsed = SkillRepository.parseSkillMd(
            """
            ---
            name: web-search
            description: Search the web
            version: 2.1.0
            ---

            # Web Search

            Use the search script.
            """.trimIndent()
        )

        assertEquals("web-search", parsed?.name)
        assertEquals("Search the web", parsed?.description)
        assertEquals("2.1.0", parsed?.version)
        assertEquals("# Web Search\n\nUse the search script.", parsed?.body)
    }

    @Test
    fun handlesBomAndCrlf() {
        val content = "﻿---\r\nname: android-dev\r\ndescription: Build Android apps\r\n---\r\nBody\r\n"
        val parsed = SkillRepository.parseSkillMd(content)

        assertEquals("android-dev", parsed?.name)
        assertEquals("Build Android apps", parsed?.description)
        assertEquals("Body", parsed?.body)
    }

    @Test
    fun foldsBlockScalarDescriptions() {
        val parsed = SkillRepository.parseSkillMd(
            """
            ---
            name: folded
            description: >
              first line
              second line
            ---
            body
            """.trimIndent()
        )
        assertEquals("first line second line", parsed?.description)
    }

    @Test
    fun keepsNewlinesInLiteralBlockScalar() {
        val parsed = SkillRepository.parseSkillMd(
            """
            ---
            name: literal
            description: |
              first line
              second line
            ---
            body
            """.trimIndent()
        )
        assertEquals("first line\nsecond line", parsed?.description)
    }

    @Test
    fun rejectsContentWithoutFrontmatterOrName() {
        assertNull(SkillRepository.parseSkillMd("# no frontmatter"))
        assertNull(SkillRepository.parseSkillMd("---\ndescription: missing name\n---\nbody"))
        assertNull(SkillRepository.parseSkillMd("---\nname: unclosed\nbody"))
    }

    @Test
    fun slugifyProducesDirectorySafeIds() {
        assertEquals("web-search", SkillRepository.slugify("Web Search"))
        assertEquals("android-dev", SkillRepository.slugify("  Android Dev!  "))
        assertEquals("a-b-c", SkillRepository.slugify("a/b:c"))
        // Names with no ASCII letters still get a stable, non-empty id.
        assertEquals(true, SkillRepository.slugify("技能").startsWith("skill-"))
    }

    @Test
    fun parsesSkillHubSkillUrls() {
        val canonical = SkillRepository.parseSkillHubUrl("https://skillhub.cn/skills/ake/dev-god")
        assertEquals("ake", canonical?.namespace)
        assertEquals("dev-god", canonical?.slug)

        val query = SkillRepository.parseSkillHubUrl(
            "https://www.skillhub.cn/skills/dev-god?namespace=ake"
        )
        assertEquals("ake", query?.namespace)
        assertEquals("dev-god", query?.slug)

        val apiHomepage = SkillRepository.parseSkillHubUrl("https://api.skillhub.cn/ake/dev-god")
        assertEquals("ake", apiHomepage?.namespace)
        assertEquals("dev-god", apiHomepage?.slug)

        assertNull(SkillRepository.parseSkillHubUrl("https://skillhub.cn/skills"))
        assertNull(SkillRepository.parseSkillHubUrl("https://example.com/skills/ake/dev-god"))
    }
}
