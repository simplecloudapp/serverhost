package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant

/** The state of one chunked upload: its target, and the temp file that holds the [bytesWritten] received so far. */
internal class ChunkUploadSession(
    val uploadId: String,
    private val target: Path,
    private val totalBytes: Long,
    val tempFile: Path,
    private val bytesWritten: Long,
    private val updatedAt: Instant,
) {

    val isComplete: Boolean
        get() = bytesWritten == totalBytes

    /** Whether no chunk was appended yet. */
    val isEmpty: Boolean
        get() = bytesWritten == 0L

    /**
     * Appends [chunk] to the temp file. If that fails, the temp file is cut back to the bytes written before, so that
     * the next chunk continues at the offset this session records.
     */
    fun appendChunk(target: Path, offset: Long, totalBytes: Long, chunk: InputStream) {
        rejectMismatch(target, totalBytes)
        rejectUnexpectedOffset(offset)
        rejectUnsafeTempFile()
        try {
            Files.newOutputStream(tempFile, StandardOpenOption.APPEND).use { output ->
                chunk.copyTo(output)
            }
        } catch (error: IOException) {
            truncateToBytesWritten(error)
            throw error
        }
    }

    fun withChunk(chunkBytes: Long, updatedAt: Instant): ChunkUploadSession {
        return ChunkUploadSession(
            uploadId = uploadId,
            target = target,
            totalBytes = totalBytes,
            tempFile = tempFile,
            bytesWritten = bytesWritten + chunkBytes,
            updatedAt = updatedAt,
        )
    }

    fun isExpired(expiresBefore: Instant): Boolean {
        return updatedAt.isBefore(expiresBefore)
    }

    /** Whether the temp file holds exactly the bytes this session recorded. */
    fun tempFileHoldsBytesWritten(): Boolean {
        return Files.size(tempFile) == bytesWritten
    }

    fun deleteTempFile() {
        Files.deleteIfExists(tempFile)
    }

    fun toResult(): FileBrowserChunkUploadManager.ChunkUploadResult {
        return FileBrowserChunkUploadManager.ChunkUploadResult(
            uploadId = uploadId,
            bytesWritten = bytesWritten,
            totalBytes = totalBytes,
            complete = isComplete,
            tempFile = tempFile,
        )
    }

    private fun rejectMismatch(target: Path, totalBytes: Long) {
        if (this.target != target || this.totalBytes != totalBytes) {
            throw RestApiRequestException("Upload id is already used for a different file", HttpStatusCode.Conflict)
        }
    }

    private fun rejectUnexpectedOffset(offset: Long) {
        if (offset != bytesWritten) {
            throw RestApiRequestException("Chunk offset does not match upload progress", HttpStatusCode.Conflict)
        }
    }

    // The upload directory is only written by the serverhost, but a process of its user could replace the temp file
    // with a link between two chunks; appending would then write through the link.
    private fun rejectUnsafeTempFile() {
        if (Files.isSymbolicLink(tempFile)) {
            throw RestApiRequestException("Upload temp path is not writable", HttpStatusCode.Forbidden)
        }
    }

    private fun truncateToBytesWritten(appendError: IOException) {
        try {
            FileChannel.open(tempFile, StandardOpenOption.WRITE).use { channel ->
                channel.truncate(bytesWritten)
            }
        } catch (truncateError: IOException) {
            appendError.addSuppressed(truncateError)
        }
    }
}
