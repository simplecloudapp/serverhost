package app.simplecloud.serverhost.shared.archive

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertNull

class ArchiveTypeTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `content that starts like bzip2 but is none is no archive`() {
        val file = directory.resolve("notes.tar.bz2")
        file.writeText("BZh is how this text file starts")

        assertNull(ArchiveType.detectForExtraction(file, ArchiveType.NO_MEMORY_LIMIT))
    }

    @Test
    fun `content that starts like gzip but has a broken header is no archive`() {
        val file = directory.resolve("broken.tar.gz")
        file.writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))

        assertNull(ArchiveType.detectForExtraction(file, ArchiveType.NO_MEMORY_LIMIT))
    }
}
