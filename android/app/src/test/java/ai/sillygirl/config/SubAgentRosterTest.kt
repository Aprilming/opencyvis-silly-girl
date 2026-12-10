package ai.sillygirl.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubAgentRosterTest {

    @Test
    fun `empty roster always contains the built-in`() {
        val roster = SubAgentRoster.normalize(emptyList())
        assertEquals(1, roster.size)
        assertEquals(SubAgentDefinition.BUILT_IN_ID, roster[0].id)
        assertTrue(roster[0].isBuiltIn)
    }

    @Test
    fun `custom entries keep order and the built-in stays first`() {
        val roster = SubAgentRoster.normalize(
            listOf(
                SubAgentDefinition(name = "B", description = "second", sortOrder = 2),
                SubAgentDefinition(name = "A", description = "first", sortOrder = 1),
            )
        )
        assertEquals(listOf("General Sub Agent", "A", "B"), roster.map { it.name })
        assertEquals(listOf(0, 1, 2), roster.map { it.sortOrder })
    }

    @Test
    fun `fields are clamped and count is bounded`() {
        val longName = "n".repeat(SubAgentLimits.NAME_MAX_LENGTH + 10)
        val longDescription = "d".repeat(SubAgentLimits.DESCRIPTION_MAX_LENGTH + 10)
        val longInstructions = "i".repeat(SubAgentLimits.INSTRUCTIONS_MAX_LENGTH + 10)
        val input = (0 until SubAgentLimits.MAX_COUNT + 3).map { index ->
            SubAgentDefinition(
                name = if (index == 0) longName else "agent-$index",
                description = longDescription,
                instructions = longInstructions,
                sortOrder = index,
            )
        }
        val roster = SubAgentRoster.normalize(input)
        assertEquals(SubAgentLimits.MAX_COUNT, roster.size)
        // roster[0] is the built-in; the first input row is the first custom.
        assertEquals(SubAgentLimits.NAME_MAX_LENGTH, roster[1].name.length)
        assertEquals(SubAgentLimits.DESCRIPTION_MAX_LENGTH, roster[1].description.length)
        assertEquals(SubAgentLimits.INSTRUCTIONS_MAX_LENGTH, roster[1].instructions.length)
    }

    @Test
    fun `custom entry cannot claim the built-in id`() {
        val fakeBuiltIn = SubAgentDefinition(
            id = SubAgentDefinition.BUILT_IN_ID,
            name = "Impostor",
            description = "not the built-in",
        )
        val roster = SubAgentRoster.normalize(listOf(fakeBuiltIn))
        assertEquals(1, roster.size)
        assertEquals(SubAgentDefinition.BUILT_IN_ID, roster[0].id)
        // The entry that owns the built-in id IS the built-in; its editable
        // name is preserved, but the id cannot be claimed by a second row.
        assertEquals("Impostor", roster[0].name)
        assertTrue(roster[0].isBuiltIn)
    }

    @Test
    fun `resolve matches case-insensitively and trims`() {
        val roster = SubAgentRoster.normalize(
            listOf(SubAgentDefinition(name = "Translator", description = "translate"))
        )
        assertEquals("Translator", SubAgentRoster.resolve("  translator ", roster)?.name)
        assertEquals(
            SubAgentDefinition.BUILT_IN_ID,
            SubAgentRoster.resolve(null, roster)?.id,
        )
        assertNull(SubAgentRoster.resolve("missing", roster))
    }

    @Test
    fun `nameIsTaken ignores the edited entry`() {
        val roster = SubAgentRoster.normalize(
            listOf(SubAgentDefinition(name = "Translator", description = "translate"))
        )
        val id = roster[1].id
        assertTrue(SubAgentRoster.nameIsTaken("translator", roster))
        assertTrue(SubAgentRoster.nameIsTaken("TRANSLATOR", roster))
        assertFalse(SubAgentRoster.nameIsTaken("translator", roster, excludingId = id))
        assertFalse(SubAgentRoster.nameIsTaken("  ", roster))
    }

    @Test
    fun `json round trip preserves the roster`() {
        val original = SubAgentRoster.normalize(
            listOf(
                SubAgentDefinition(
                    name = "Researcher",
                    description = "find things",
                    instructions = "be thorough",
                )
            )
        )
        val decoded = SubAgentRepository.decode(SubAgentRepository.encode(original))
        assertEquals(original.size, decoded.size)
        assertEquals(original[0].name, decoded[0].name)
        assertEquals(original[1].name, decoded[1].name)
        assertEquals(original[1].description, decoded[1].description)
        assertEquals(original[1].instructions, decoded[1].instructions)
    }

    @Test
    fun `corrupt json falls back to the built-in only`() {
        val decoded = SubAgentRepository.decode("{not an array")
        assertEquals(1, decoded.size)
        assertEquals(SubAgentDefinition.BUILT_IN_ID, decoded[0].id)
    }
}
