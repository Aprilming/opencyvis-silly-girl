package ai.sillygirl.soul

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SoulLibraryTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SoulStore.soulsDir(context).deleteRecursively()
        SoulStore.fileLocation(context).delete()
        SoulStore.iconFileLocation(context).delete()
    }

    @Test
    fun `create multiple custom souls, switch active soul, delete and restore built-ins`() {
        SoulStore.ensureExists(context)
        val initial = SoulStore.listSouls(context)
        assertEquals(SoulPresets.all().size, initial.size)
        assertTrue(initial.any { it.id == "m" && it.file.metadata.name == "M" })

        val custom1 = SoulStore.saveSoul(
            context,
            id = null,
            file = SoulFile(
                metadata = SoulMetadata("自定义一号", "", "🧠", "简洁", "zh"),
                body = "自定义一号正文",
            ),
            activate = true,
        )
        val custom2 = SoulStore.saveSoul(
            context,
            id = null,
            file = SoulFile(
                metadata = SoulMetadata("自定义二号", "", "🎯", "犀利", "auto"),
                body = "自定义二号正文",
            ),
            activate = false,
        )

        val afterCreate = SoulStore.listSouls(context)
        assertEquals(initial.size + 2, afterCreate.size)
        assertEquals(custom1.id, SoulStore.activeSoulId(context))
        assertEquals("自定义一号", SoulStore.load(context)?.metadata?.name)

        // Switch to built-in M
        val selectedM = SoulStore.selectSoul(context, "m")
        assertNotNull(selectedM)
        assertEquals("m", SoulStore.activeSoulId(context))
        assertEquals("M", SoulStore.load(context)?.metadata?.name)

        // Modify built-in M and delete built-in it_xiaoy
        SoulStore.saveSoul(
            context,
            id = "m",
            file = selectedM!!.file.copy(body = "临时改写"),
            activate = true,
        )
        assertTrue(SoulStore.deleteSoul(context, "it_xiaoy"))
        assertTrue(SoulStore.listSouls(context).none { it.id == "it_xiaoy" })

        // One-click restore built-in souls: restores M & it_xiaoy while keeping custom souls
        val restored = SoulStore.restoreBuiltInSouls(context)
        assertTrue(restored.any { it.id == "it_xiaoy" })
        assertTrue(restored.any { it.id == custom1.id })
        assertTrue(restored.any { it.id == custom2.id })
        val restoredM = restored.first { it.id == "m" }
        assertTrue(restoredM.file.body.contains("如无必要，勿增实体"))
        // Active SOUL.md should also reflect restored M
        assertTrue(SoulStore.load(context)!!.body.contains("如无必要，勿增实体"))
    }
}
