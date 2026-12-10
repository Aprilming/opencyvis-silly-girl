package ai.sillygirl.sandbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Exercises the two rootfs images end to end: the minimal Alpine image and the
 * image with the development toolchain. Leaves the full image installed.
 */
@RunWith(AndroidJUnit4::class)
class RootfsVariantInstrumentedTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun installsMinimalThenFullVariant() = runBlocking {
        val rootfs = RootfsManager.getInstance(context)

        if (rootfs.isInstalled) {
            rootfs.reset(keepUserData = false, variant = RootfsVariant.MINIMAL)
        } else {
            rootfs.installIfNeeded(RootfsVariant.MINIMAL)
        }

        assertEquals(RootfsVariant.MINIMAL, rootfs.installedVariant)
        assertEquals("minimal", File(rootfs.rootfsDir, ".variant").readText().trim())
        assertTrue("minimal image must include apk", File(rootfs.rootfsDir, "sbin/apk").exists())
        assertFalse(
            "minimal image must not include python3",
            File(rootfs.rootfsDir, "usr/bin/python3").exists(),
        )

        rootfs.reset(keepUserData = false, variant = RootfsVariant.FULL)

        assertEquals(RootfsVariant.FULL, rootfs.installedVariant)
        assertEquals("full", File(rootfs.rootfsDir, ".variant").readText().trim())
        for (path in listOf("usr/bin/python3", "usr/bin/node", "usr/bin/git", "usr/bin/gcc", "usr/bin/vim")) {
            val file = File(rootfs.rootfsDir, path)
            assertTrue("full image must include $path", file.exists())
            if (path != "usr/bin/python3" && path != "usr/bin/node") {
                assertTrue("$path must be executable", file.canExecute())
            }
        }
    }
}
