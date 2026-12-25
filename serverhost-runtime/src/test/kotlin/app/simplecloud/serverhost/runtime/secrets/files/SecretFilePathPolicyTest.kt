package app.simplecloud.serverhost.runtime.secrets.files

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SecretFilePathPolicyTest {

    @TempDir
    lateinit var root: Path

    @Test
    fun `rejects paths that normalize to the server directory`() {
        assertFailsWith<IllegalArgumentException> {
            SecretFilePathPolicy.validateRelative("directory/..")
        }
    }

    @Test
    fun `accepts an existing path without symbolic links`() {
        root.resolve("a/b").createDirectories().resolve("file.yml").writeText("")

        SecretFilePathPolicy.requireSafeExisting(root, root.resolve("a/b/file.yml"))
    }

    @Test
    fun `rejects an existing path with a missing segment`() {
        root.resolve("a").createDirectories()

        val error = assertFailsWith<IllegalArgumentException> {
            SecretFilePathPolicy.requireSafeExisting(root, root.resolve("a/missing/file.yml"))
        }
        assertTrue(error.message.orEmpty().startsWith("Required path is missing"))
    }

    @Test
    fun `rejects an existing path through a symbolic link`() {
        root.resolve("target").createDirectories().resolve("file.yml").writeText("")
        Files.createSymbolicLink(root.resolve("link"), root.resolve("target"))

        val error = assertFailsWith<IllegalArgumentException> {
            SecretFilePathPolicy.requireSafeExisting(root, root.resolve("link/file.yml"))
        }
        assertTrue(error.message.orEmpty().startsWith("Symbolic links are not allowed"))
    }

    @Test
    fun `creates every missing directory segment`() {
        root.resolve("a").createDirectories()

        SecretFilePathPolicy.ensureSafeDirectory(root, root.resolve("a/b/c"))

        assertTrue(root.resolve("a/b/c").isDirectory())
    }

    @Test
    fun `rejects a directory path through a file`() {
        root.resolve("a").createDirectories().resolve("file").writeText("")

        val error = assertFailsWith<IllegalArgumentException> {
            SecretFilePathPolicy.ensureSafeDirectory(root, root.resolve("a/file/c"))
        }
        assertTrue(error.message.orEmpty().startsWith("Internal secret path is not a directory"))
    }

    @Test
    fun `rejects a directory path through a symbolic link`() {
        root.resolve("target").createDirectories()
        Files.createSymbolicLink(root.resolve("link"), root.resolve("target"))

        assertFailsWith<IllegalArgumentException> {
            SecretFilePathPolicy.ensureSafeDirectory(root, root.resolve("link/c"))
        }
        assertTrue(!Files.exists(root.resolve("target/c")))
    }
}
