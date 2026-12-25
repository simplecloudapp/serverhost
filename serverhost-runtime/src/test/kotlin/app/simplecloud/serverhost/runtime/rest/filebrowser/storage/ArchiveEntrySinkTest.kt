package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.shared.archive.ArchiveType
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ArchiveEntrySinkTest {

    @TempDir
    lateinit var tempDir: Path

    // Compress checks the path first. A symbolic link swapped in after that check must not add the file it points to.
    @Test
    fun `a file that is a symbolic link fails to open instead of adding the file it points to`() {
        val directory = Files.createTempDirectory(tempDir, "archive-entry-sink")
        val outsideFile = Files.createTempFile(tempDir, "outside-the-root", ".txt")
        outsideFile.writeText("not part of the archive")
        val link = Files.createSymbolicLink(directory.resolve("server.properties"), outsideFile)

        for (extension in listOf("zip", "tar", "tar.gz", "7z")) {
            val archive = directory.resolve("archive.$extension")
            val type = requireNotNull(ArchiveType.fromFileName(archive))
            ArchiveEntrySink.create(archive, type).use { sink ->
                assertFailsWith<IOException>(extension) { sink.putFile(link, "server.properties") }
            }
        }

        val zipEntryNames = listZipEntryNames(directory.resolve("archive.zip"))
        assertEquals(emptyList(), zipEntryNames)
    }
}
