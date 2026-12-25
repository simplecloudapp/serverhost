package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.inputStream
import kotlin.io.path.outputStream

/**
 * Assembles chunked uploads in [uploadDirectory], one temp file per upload, until every byte arrived.
 *
 * Each chunk is first received into a file of its own and only then appended to the upload's temp file under the
 * upload's lock. Receiving takes as long as the network does; this way the lock is held only for the append, and a
 * chunk that fails half-way never touches the temp file.
 */
class FileBrowserChunkUploadManager(
    private val uploadDirectory: Path,
    private val limits: FileBrowserLimits = FileBrowserLimits.DEFAULT,
    private val uploadExpiresAfter: Duration = Duration.ofHours(1),
    private val clock: Clock = Clock.systemUTC(),
) {

    private val sessions = ConcurrentHashMap<String, ChunkUploadSession>()

    /** The upload locks; only an upload with a session keeps its lock. */
    internal val locks = ChunkUploadLocks()

    /** Deletes what earlier runs left in the upload directory: their uploads can't be continued. */
    fun clearUploadDirectory() {
        deleteRecursively(uploadDirectory)
        uploadDirectory.createDirectories()
    }

    suspend fun appendChunk(
        uploadId: String,
        target: Path,
        offset: Long,
        totalBytes: Long,
        channel: ByteReadChannel,
    ): ChunkUploadResult {
        val cleanUploadId = validateUploadId(uploadId)
        validateUploadRange(offset, totalBytes, limits.maxChunkedUploadBytes)
        removeExpiredSessions()
        uploadDirectory.createDirectories()

        val chunkFile = Files.createTempFile(uploadDirectory, "$cleanUploadId-", ".chunk")
        try {
            val chunkBytes = receiveChunk(channel, chunkFile, offset, totalBytes)
            return recordChunk(
                uploadId = cleanUploadId,
                target = target.toAbsolutePath().normalize(),
                offset = offset,
                totalBytes = totalBytes,
                chunkFile = chunkFile,
                chunkBytes = chunkBytes,
            )
        } finally {
            Files.deleteIfExists(chunkFile)
        }
    }

    private fun recordChunk(
        uploadId: String,
        target: Path,
        offset: Long,
        totalBytes: Long,
        chunkFile: Path,
        chunkBytes: Long,
    ): ChunkUploadResult {
        val lock = locks.lock(uploadId)
        try {
            val session = getOrCreateSession(uploadId, target, offset, totalBytes)
            val updatedAt = clock.instant()
            appendChunkOrDropEmptySession(session, target, offset, totalBytes, chunkFile)
            val updatedSession = session.withChunk(chunkBytes, updatedAt)
            completeOrStoreSession(session, updatedSession)
            return updatedSession.toResult()
        } finally {
            // An upload without a session, because it is complete or because this chunk could not start it, needs
            // no lock.
            if (!sessions.containsKey(uploadId)) {
                locks.retire(uploadId, lock)
            }
            lock.unlock()
        }
    }

    // A session whose first chunk failed is dropped, so that it doesn't wait for its expiry.
    private fun appendChunkOrDropEmptySession(
        session: ChunkUploadSession,
        target: Path,
        offset: Long,
        totalBytes: Long,
        chunkFile: Path,
    ) {
        try {
            chunkFile.inputStream().use { chunk ->
                session.appendChunk(target, offset, totalBytes, chunk)
            }
        } catch (error: IOException) {
            if (session.isEmpty) {
                sessions.remove(session.uploadId, session)
                session.deleteTempFile()
            }
            throw error
        }
    }

    /**
     * Completes the session if the chunk completed the upload ([completeSession], which answers 409 when the temp file
     * doesn't hold exactly the uploaded bytes), otherwise stores it. Runs under the upload lock, which cleanup also
     * takes before it removes a session, so [previousSession] is still the stored one.
     */
    private fun completeOrStoreSession(previousSession: ChunkUploadSession, updatedSession: ChunkUploadSession) {
        when {
            updatedSession.isComplete -> completeSession(updatedSession)

            else -> check(sessions.replace(updatedSession.uploadId, previousSession, updatedSession)) {
                "Upload session ${updatedSession.uploadId} changed while its lock was held"
            }
        }
    }

    // Ends the session; its temp file is handed to the caller only if it holds exactly the uploaded bytes.
    private fun completeSession(session: ChunkUploadSession) {
        sessions.remove(session.uploadId)
        if (!session.tempFileHoldsBytesWritten()) {
            session.deleteTempFile()
            throw RestApiRequestException("Upload temp file does not match the uploaded size", HttpStatusCode.Conflict)
        }
    }

    private fun getOrCreateSession(
        uploadId: String,
        target: Path,
        offset: Long,
        totalBytes: Long,
    ): ChunkUploadSession {
        val existing = sessions[uploadId]
        if (existing != null) {
            return existing
        }
        if (offset != 0L) {
            throw RestApiRequestException("Chunk offset does not match upload progress", HttpStatusCode.Conflict)
        }

        val tempFile = Files.createTempFile(uploadDirectory, "$uploadId-", ".tmp")
        val now = clock.instant()
        val session = ChunkUploadSession(
            uploadId = uploadId,
            target = target,
            totalBytes = totalBytes,
            tempFile = tempFile,
            bytesWritten = 0,
            updatedAt = now,
        )
        sessions[uploadId] = session
        return session
    }

    private suspend fun receiveChunk(
        channel: ByteReadChannel,
        chunkFile: Path,
        offset: Long,
        totalBytes: Long,
    ): Long {
        val chunkByteLimit = minOf(limits.maxChunkBytes, totalBytes - offset)
        val chunkBytes = chunkFile.outputStream().use { output ->
            copyLimited(channel, output, chunkByteLimit, "Upload chunk is too large")
        }
        if (chunkBytes == 0L) {
            throw RestApiRequestException("Upload chunk is empty", HttpStatusCode.BadRequest)
        }
        return chunkBytes
    }

    private fun removeExpiredSessions() {
        val expiresBefore = clock.instant().minus(uploadExpiresAfter)
        for (session in expiredSessions(expiresBefore)) {
            removeExpiredSession(session)
        }
    }

    internal fun expiredSessions(expiresBefore: Instant): List<ChunkUploadSession> {
        return sessions.values.filter { session -> session.isExpired(expiresBefore) }
    }

    /**
     * Removes [session] with its temp file if it is still the stored state of its upload. It skips an upload whose
     * lock is held: a chunk is being recorded, so the upload is live again. A chunk that replaced the session since it
     * was found expired made it live again too.
     */
    internal fun removeExpiredSession(session: ChunkUploadSession) {
        val lock = locks.tryLock(session.uploadId) ?: return
        try {
            if (sessions.remove(session.uploadId, session)) {
                locks.retire(session.uploadId, lock)
                session.deleteTempFile()
            }
        } finally {
            lock.unlock()
        }
    }

    data class ChunkUploadResult(
        val uploadId: String,
        val bytesWritten: Long,
        val totalBytes: Long,
        val complete: Boolean,
        val tempFile: Path,
    )
}

private val UPLOAD_ID_PATTERN = Regex("[A-Za-z0-9_-]{8,80}")

private fun validateUploadId(uploadId: String): String {
    val cleanUploadId = uploadId.trim()
    if (!UPLOAD_ID_PATTERN.matches(cleanUploadId)) {
        throw RestApiRequestException("Invalid upload id", HttpStatusCode.BadRequest)
    }
    return cleanUploadId
}

private fun validateUploadRange(offset: Long, totalBytes: Long, maxTotalBytes: Long) {
    val totalBytesAllowed = totalBytes in 1..maxTotalBytes
    val offsetInUpload = offset in 0..<totalBytes
    if (!totalBytesAllowed || !offsetInUpload) {
        throw RestApiRequestException("Invalid chunk upload range", HttpStatusCode.BadRequest)
    }
}
