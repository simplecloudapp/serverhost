package app.simplecloud.serverhost.runtime.secrets.files

import org.junit.jupiter.api.Assumptions.assumeFalse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecretFileLocatorTest {

    private val tempDir = Files.createTempDirectory("SecretFileLocatorTest")
    private val serverDirectory = Files.createTempDirectory(tempDir, "secret-file-locator").toRealPath()

    @AfterTest
    fun deleteTempDir() {
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `discovers placeholder files outside the internal directory`() {
        serverDirectory.resolve("config.yml").writeText("password: {{ secrets.db }}")
        serverDirectory.resolve("plain.txt").writeText("no placeholders in here")
        serverDirectory.resolve("plugins").createDirectories().resolve("env.properties")
            .writeText("token={{ env.TOKEN }}")
        serverDirectory.resolve(".simplecloud/secrets").createDirectories().resolve("manifest.yml")
            .writeText("value: {{ secrets.db }}")

        val result = SecretFileLocator.discover(serverDirectory)

        assertEquals(setOf(Path.of("config.yml"), Path.of("plugins/env.properties")), result.paths)
        assertTrue(result.complete)
    }

    @Test
    fun `reports an incomplete discovery when a file cannot be inspected`() {
        serverDirectory.resolve("config.yml").writeText("password: {{ secrets.db }}")
        val unreadable = serverDirectory.resolve("unreadable.yml")
        unreadable.writeText("password: {{ secrets.other }}")
        Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("---------"))
        assumeFalse(Files.isReadable(unreadable), "file permissions are not enforced for this user")

        val result = SecretFileLocator.discover(serverDirectory)

        assertEquals(setOf(Path.of("config.yml")), result.paths)
        assertFalse(result.complete)
    }
}
