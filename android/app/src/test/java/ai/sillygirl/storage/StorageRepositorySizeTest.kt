package ai.sillygirl.storage

import ai.sillygirl.sandbox.ExternalMountStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class StorageRepositorySizeTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `directory size counts regular files`() {
        val root = temp.newFolder("root")
        File(root, "a.txt").writeBytes(ByteArray(10))
        File(root, "nested").mkdirs()
        File(root, "nested/b.bin").writeBytes(ByteArray(25))

        assertEquals(35L, StorageRepository.directorySize(root))
    }

    @Test
    fun `file symlink does not inflate the size`() {
        val root = temp.newFolder("root")
        File(root, "real.bin").writeBytes(ByteArray(64))
        Files.createSymbolicLink(File(root, "link.bin").toPath(), File(root, "real.bin").toPath())

        assertEquals(64L, StorageRepository.directorySize(root))
    }

    @Test
    fun `directory symlink is not descended`() {
        val root = temp.newFolder("root")
        val outside = temp.newFolder("outside")
        File(outside, "other.bin").writeBytes(ByteArray(100))
        File(root, "inside.bin").writeBytes(ByteArray(7))
        Files.createSymbolicLink(File(root, "escape").toPath(), outside.toPath())

        assertEquals(7L, StorageRepository.directorySize(root))
    }

    @Test
    fun `mount names are sanitized for linux paths`() {
        assertEquals("My_Vault", ExternalMountStore.sanitizeName("My Vault"))
        assertEquals("中文目录", ExternalMountStore.sanitizeName("中文目录"))
        assertEquals("a_b", ExternalMountStore.sanitizeName("a/b"))
        assertNull(ExternalMountStore.sanitizeName("  "))
        assertNull(ExternalMountStore.sanitizeName(".."))
    }
}
