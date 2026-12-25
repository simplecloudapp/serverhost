package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileManifestManager
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ExtractedEntryPlacerTest {

    @TempDir
    lateinit var root: Path

    private val placer = ExtractedEntryPlacer(SecretFileManifestManager(SecretFileAccessCoordinator()))

    // A staging folder that can't be written to makes the move of its entry fail after the destination was created.
    @Test
    fun `a move that fails removes the destination folders the placement created`() {
        val staging = root.resolve("staging").createDirectories()
        staging.resolve("server.properties").writeText("motd=SimpleCloud")
        val destination = root.resolve("created").resolve("destination")
        Files.setPosixFilePermissions(staging, PosixFilePermissions.fromString("r-x------"))
        try {
            assumeFalse(Files.isWritable(staging), "the user can write to read-only directories")

            assertFailsWith<IOException> { placer.place(staging, destination, replace = false) }

            val rootEntries = root.listDirectoryEntries().map { entry -> entry.name }
            assertEquals(listOf("staging"), rootEntries)
            assertFalse(destination.exists())
        } finally {
            Files.setPosixFilePermissions(staging, PosixFilePermissions.fromString("rwx------"))
        }
    }
}
