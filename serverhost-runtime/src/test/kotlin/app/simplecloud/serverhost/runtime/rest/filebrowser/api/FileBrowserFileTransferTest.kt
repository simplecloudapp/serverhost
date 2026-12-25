package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.filebrowser.api.FileBrowserTestServer.Grant
import io.ktor.http.HttpHeaders
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class FileBrowserFileTransferTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `download serves a byte range of a large file`() {
        val content = ByteArray(12 * 1024 * 1024 + 17) { index -> (index % 251).toByte() }
        val root = Files.createTempDirectory(tempDir, "file-browser-range").resolve("root").createDirectories()
        root.resolve("large.bin").writeBytes(content)
        val rangeStart = 5L * 1024L * 1024L
        val rangeEnd = rangeStart + 1024L * 1024L - 1L
        val expectedRange = content.copyOfRange(rangeStart.toInt(), rangeEnd.toInt() + 1)

        FileBrowserTestServer(root).use { server ->
            server.send(
                method = "GET",
                pathAndQuery = "/v0/file-browser/files/download?root=root&path=large.bin",
                grants = listOf(Grant("read", "large.bin")),
                headers = mapOf(HttpHeaders.Range to "bytes=$rangeStart-$rangeEnd"),
            ).use { response ->
                assertEquals(206, response.code)
                assertEquals("bytes", response.header(HttpHeaders.AcceptRanges))
                assertEquals("bytes $rangeStart-$rangeEnd/${content.size}", response.header(HttpHeaders.ContentRange))
                assertEquals("attachment; filename=large.bin", response.header(HttpHeaders.ContentDisposition))
                assertContentEquals(expectedRange, response.body?.bytes())
            }
        }
    }

    @Test
    fun `download serves a whole file without a range`() {
        val content = "whole file".toByteArray()
        val root = Files.createTempDirectory(tempDir, "file-browser-download").resolve("root").createDirectories()
        root.resolve("small.txt").writeBytes(content)

        FileBrowserTestServer(root).use { server ->
            server.send(
                method = "GET",
                pathAndQuery = "/v0/file-browser/files/download?root=root&path=small.txt",
                grants = listOf(Grant("read", "small.txt")),
            ).use { response ->
                assertEquals(200, response.code)
                assertEquals(content.size.toString(), response.header(HttpHeaders.ContentLength))
                assertContentEquals(content, response.body?.bytes())
            }
        }
    }
}
