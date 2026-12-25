package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChunkUploadSessionTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `a chunk that fails part-way is cut back to the bytes written before`() {
        val target = Files.createTempDirectory(tempDir, "chunk-upload-target").resolve("plugin.jar")
        val tempFile = Files.createTempFile(tempDir, "chunk-upload", ".tmp")
        tempFile.writeText("hello ")
        val session = ChunkUploadSession(
            uploadId = "upload-failing",
            target = target,
            totalBytes = 11,
            tempFile = tempFile,
            bytesWritten = 6,
            updatedAt = Instant.now(),
        )
        val chunkThatFailsAfterThreeBytes =
            SequenceInputStream(ByteArrayInputStream("wor".toByteArray()), FailingInput())

        assertFailsWith<IOException> {
            session.appendChunk(target, 6, 11, chunkThatFailsAfterThreeBytes)
        }

        assertEquals("hello ", tempFile.readText())
    }

    private class FailingInput : InputStream() {
        override fun read(): Int = throw IOException("connection lost")

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw IOException("connection lost")
    }
}
