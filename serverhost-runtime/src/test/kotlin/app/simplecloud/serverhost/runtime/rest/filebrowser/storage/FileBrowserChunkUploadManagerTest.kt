package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileBrowserChunkUploadManagerTest {

    private val tempDir = Files.createTempDirectory("FileBrowserChunkUploadManagerTest")
    private val uploadDirectory = Files.createTempDirectory(tempDir, "file-browser-chunk-uploads")
    private val target = Files.createTempDirectory(tempDir, "file-browser-chunk-target").resolve("plugin.jar")
    private val uploads = FileBrowserChunkUploadManager(uploadDirectory)

    @AfterTest
    fun deleteTempDir() {
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `tracks progress across chunks and completes at the total size`() = runTest {
        val first = uploads.appendChunk("upload-progress", target, 0, 11, ByteReadChannel("hello "))
        val second = uploads.appendChunk("upload-progress", target, 6, 11, ByteReadChannel("world"))

        assertEquals(6, first.bytesWritten)
        assertFalse(first.complete)
        assertEquals(11, second.bytesWritten)
        assertTrue(second.complete)
        assertEquals(first.tempFile, second.tempFile)
        assertEquals("hello world", second.tempFile.readText())
    }

    @Test
    fun `rejected chunks do not advance the upload`() = runTest {
        uploads.appendChunk("upload-rejected", target, 0, 11, ByteReadChannel("hello "))

        val tooLarge = assertFailsWith<RestApiRequestException> {
            uploads.appendChunk("upload-rejected", target, 6, 11, ByteReadChannel("world!"))
        }
        val empty = assertFailsWith<RestApiRequestException> {
            uploads.appendChunk("upload-rejected", target, 6, 11, ByteReadChannel(ByteArray(0)))
        }
        val result = uploads.appendChunk("upload-rejected", target, 6, 11, ByteReadChannel("world"))

        assertEquals(HttpStatusCode.PayloadTooLarge, tooLarge.status)
        assertEquals(HttpStatusCode.BadRequest, empty.status)
        assertTrue(result.complete)
        assertEquals("hello world", result.tempFile.readText())
    }

    @Test
    fun `completed upload ids can be reused for a new upload`() = runTest {
        val completed = uploads.appendChunk("upload-reused", target, 0, 5, ByteReadChannel("first"))
        val otherTarget = target.resolveSibling("other.jar")

        val conflict = assertFailsWith<RestApiRequestException> {
            uploads.appendChunk("upload-reused", otherTarget, 5, 10, ByteReadChannel("again"))
        }
        val restarted = uploads.appendChunk("upload-reused", otherTarget, 0, 10, ByteReadChannel("again"))

        assertTrue(completed.complete)
        assertEquals(HttpStatusCode.Conflict, conflict.status)
        assertFalse(restarted.complete)
        assertEquals(5, restarted.bytesWritten)
    }

    @Test
    fun `only an upload with a session keeps its lock`() = runTest {
        val conflict = assertFailsWith<RestApiRequestException> {
            uploads.appendChunk("upload-locks", target, 5, 10, ByteReadChannel("world"))
        }
        val lockAfterConflict = uploads.locks.tryLock("upload-locks")
        uploads.appendChunk("upload-locks", target, 0, 10, ByteReadChannel("hello"))
        val lockWhileRunning = uploads.locks.tryLock("upload-locks")
        lockWhileRunning?.unlock()
        val completed = uploads.appendChunk("upload-locks", target, 5, 10, ByteReadChannel("world"))
        val lockAfterCompletion = uploads.locks.tryLock("upload-locks")

        assertEquals(HttpStatusCode.Conflict, conflict.status)
        assertNull(lockAfterConflict)
        assertNotNull(lockWhileRunning)
        assertTrue(completed.complete)
        assertNull(lockAfterCompletion)
    }

    @Test
    fun `cleanup keeps a session that a newer chunk replaced after it was found expired`() = runTest {
        val now = Instant.now()
        val uploads =
            FileBrowserChunkUploadManager(
                uploadDirectory,
                uploadExpiresAfter = Duration.ofHours(1),
                clock = Clock.fixed(now, ZoneOffset.UTC),
            )
        uploads.appendChunk("upload-race", target, 0, 15, ByteReadChannel("hello "))

        val foundExpired = uploads.expiredSessions(now.plus(Duration.ofHours(2)))
        val second = uploads.appendChunk("upload-race", target, 6, 15, ByteReadChannel("world"))
        foundExpired.forEach(uploads::removeExpiredSession)
        val third = uploads.appendChunk("upload-race", target, 11, 15, ByteReadChannel("!!!!"))

        assertEquals(1, foundExpired.size)
        assertTrue(second.tempFile.exists())
        assertTrue(third.complete)
        assertEquals("hello world!!!!", third.tempFile.readText())
    }

    @Test
    fun `cleanup drops an expired session together with its temp file`() = runTest {
        val now = Instant.now()
        val uploads =
            FileBrowserChunkUploadManager(
                uploadDirectory,
                uploadExpiresAfter = Duration.ofHours(1),
                clock = Clock.fixed(now, ZoneOffset.UTC),
            )
        val first = uploads.appendChunk("upload-expired", target, 0, 11, ByteReadChannel("hello "))

        uploads.expiredSessions(now.plus(Duration.ofHours(2))).forEach(uploads::removeExpiredSession)
        val conflict = assertFailsWith<RestApiRequestException> {
            uploads.appendChunk("upload-expired", target, 6, 11, ByteReadChannel("world"))
        }

        assertFalse(first.tempFile.exists())
        assertEquals(HttpStatusCode.Conflict, conflict.status)
    }

    @Test
    fun `cleanup skips an expired session while a chunk for it is being recorded`() = runTest {
        val now = Instant.now()
        val clock = HookClock(now)
        val uploads =
            FileBrowserChunkUploadManager(uploadDirectory, uploadExpiresAfter = Duration.ofHours(1), clock = clock)
        uploads.appendChunk("upload-in-flight", target, 0, 15, ByteReadChannel("hello "))
        val foundExpired = AtomicReference<List<ChunkUploadSession>>()

        // The second clock read of the next chunk happens after it has read the session, under the upload lock.
        clock.onRead(2) {
            thread {
                val expired = uploads.expiredSessions(now.plus(Duration.ofHours(2)))
                expired.forEach(uploads::removeExpiredSession)
                foundExpired.set(expired)
            }.join()
        }
        val second = uploads.appendChunk("upload-in-flight", target, 6, 15, ByteReadChannel("world"))
        val third = uploads.appendChunk("upload-in-flight", target, 11, 15, ByteReadChannel("!!!!"))

        assertEquals(1, foundExpired.get().size)
        assertEquals(11, second.bytesWritten)
        assertTrue(third.complete)
        assertEquals("hello world!!!!", third.tempFile.readText())
    }

    @Test
    fun `clearing the upload directory deletes what an earlier run left`() {
        val leftChunk = Files.createTempFile(uploadDirectory, "upload-earlier-", ".chunk")
        val leftUpload = Files.createTempFile(uploadDirectory, "upload-earlier-", ".tmp")

        uploads.clearUploadDirectory()

        assertFalse(leftChunk.exists())
        assertFalse(leftUpload.exists())
        assertTrue(uploadDirectory.exists())
    }

    @Test
    fun `drops an upload whose first chunk could not be appended`() = runTest {
        val clock = HookClock(Instant.now())
        val uploads = FileBrowserChunkUploadManager(uploadDirectory, clock = clock)
        // The third clock read of a first chunk happens after its session was created, before the chunk is appended.
        clock.onRead(3) {
            Files.list(uploadDirectory).use { files ->
                files.filter { file -> file.fileName.toString().endsWith(".chunk") }.toList()
            }.forEach(Files::delete)
        }

        assertFailsWith<IOException> {
            uploads.appendChunk("upload-first-fails", target, 0, 11, ByteReadChannel("hello "))
        }
        val continued = assertFailsWith<RestApiRequestException> {
            uploads.appendChunk("upload-first-fails", target, 6, 11, ByteReadChannel("world"))
        }

        assertEquals(HttpStatusCode.Conflict, continued.status)
        assertNull(uploads.locks.tryLock("upload-first-fails"))
        assertEquals(emptyList(), Files.list(uploadDirectory).use { files -> files.toList() })
    }

    @Test
    fun `refuses to complete an upload whose temp file holds other bytes than were uploaded`() = runTest {
        val first = uploads.appendChunk("upload-tampered", target, 0, 11, ByteReadChannel("hello "))
        Files.writeString(first.tempFile, "!", StandardOpenOption.APPEND)

        val error = assertFailsWith<RestApiRequestException> {
            uploads.appendChunk("upload-tampered", target, 6, 11, ByteReadChannel("world"))
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertFalse(first.tempFile.exists())
        assertNull(uploads.locks.tryLock("upload-tampered"))
    }

    /**
     * A clock fixed at [instant] that runs a hook on one chosen read.
     */
    private class HookClock(private val instant: Instant) : Clock() {
        private val readsUntilHook = AtomicInteger(0)
        private val hook = AtomicReference<() -> Unit> {}

        fun onRead(read: Int, action: () -> Unit) {
            hook.set(action)
            readsUntilHook.set(read)
        }

        override fun instant(): Instant {
            if (readsUntilHook.get() > 0 && readsUntilHook.decrementAndGet() == 0) {
                hook.get().invoke()
            }
            return instant
        }

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this
    }
}
