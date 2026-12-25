package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.FileBrowserRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.ChunkUploadResponse
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserEntry
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserTextResponse
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileEditorView
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileManifestManager
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileReconciler
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileReference
import app.simplecloud.serverhost.shared.files.replaceAtomically
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import java.nio.channels.FileChannel
import java.nio.charset.MalformedInputException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.readText

/**
 * Reads, downloads and uploads file contents for the file browser. A file the secret manifest lists is only read with
 * its secrets as placeholders, and only saved when the new content still identifies every secret.
 */
internal class FileBrowserTransfers(
    secretFileAccessCoordinator: SecretFileAccessCoordinator,
    private val chunkUploads: FileBrowserChunkUploadManager,
    private val limits: FileBrowserLimits,
) {

    private val secretLocks = FileBrowserSecretLocks(secretFileAccessCoordinator)
    private val manifests = SecretFileManifestManager(secretFileAccessCoordinator)

    fun readText(file: FileBrowserPath): FileBrowserTextResponse {
        requireRegularFile(file.absolute)
        return secretLocks.read(file.absolute) {
            val visibleContent = findVisibleContent(file.absolute)
            when (visibleContent) {
                VisibleContent.Unmanaged -> textResponse(file, readTextWithinLimit(file.absolute), emptyList())

                is VisibleContent.WithPlaceholders ->
                    textResponse(file, visibleContent.content, visibleContent.secretReferences)
            }
        }
    }

    fun openDownload(file: FileBrowserPath): FileDownload {
        requireRegularFile(file.absolute)
        val fileName = file.absolute.name
        return secretLocks.read(file.absolute) {
            val visibleContent = findVisibleContent(file.absolute)
            when (visibleContent) {
                VisibleContent.Unmanaged -> FileDownload.OpenFile(fileName, FileChannel.open(file.absolute))
                is VisibleContent.WithPlaceholders -> FileDownload.PlaceholderText(fileName, visibleContent.content)
            }
        }
    }

    suspend fun write(file: FileBrowserPath, channel: ByteReadChannel) {
        rejectUnwritableFileTarget(file)
        // In the nearest existing directory of the file, so that moving it there stays on one file system.
        val stagedFile = FileBrowserStaging.removeLeftoversAndCreateFile(
            nearestExistingDirectory(file.absolute.parent),
            StagingFileKind.UPLOAD,
        )
        try {
            val uploadedBytes = stagedFile.outputStream().use { output ->
                copyLimited(channel, output, limits.maxUploadBytes, "Upload is too large")
            }
            secretLocks.write(file.absolute) {
                rejectEmptyReplacement(file.absolute, uploadedBytes)
                commitUpload(stagedFile, file.absolute, uploadedBytes)
            }
        } finally {
            Files.deleteIfExists(stagedFile)
        }
    }

    suspend fun writeChunk(
        file: FileBrowserPath,
        uploadId: String,
        offset: Long,
        totalBytes: Long,
        channel: ByteReadChannel,
    ): ChunkUploadResponse {
        rejectUnwritableFileTarget(file)
        val upload = chunkUploads.appendChunk(uploadId, file.absolute, offset, totalBytes, channel)
        val entry = when {
            upload.complete -> commitChunkedUpload(file, upload)
            else -> null
        }
        return ChunkUploadResponse(
            root = file.requestedRootId,
            path = file.relativeToRequestedRoot(),
            uploadId = upload.uploadId,
            bytesWritten = upload.bytesWritten,
            totalBytes = upload.totalBytes,
            complete = upload.complete,
            entry = entry,
        )
    }

    // The upload's temp file is deleted whatever fails, also creating the staging file.
    private fun commitChunkedUpload(
        file: FileBrowserPath,
        upload: FileBrowserChunkUploadManager.ChunkUploadResult,
    ): FileBrowserEntry {
        try {
            commitThroughStagingFile(file, upload)
        } finally {
            Files.deleteIfExists(upload.tempFile)
        }
        return readEntry(file.absolute, file.relativeToRequestedRoot())
    }

    // The upload's temp file is in the serverhost's cache directory, which may be on another file system than the
    // target. It is first moved to a staging file next to the target, which copies it only across file systems, so
    // that moving it into place is atomic and the target never shows a half-written file.
    private fun commitThroughStagingFile(
        file: FileBrowserPath,
        upload: FileBrowserChunkUploadManager.ChunkUploadResult,
    ) {
        val stagedFile = FileBrowserStaging.removeLeftoversAndCreateFile(
            nearestExistingDirectory(file.absolute.parent),
            StagingFileKind.UPLOAD,
        )
        try {
            Files.move(upload.tempFile, stagedFile, StandardCopyOption.REPLACE_EXISTING)
            secretLocks.write(file.absolute) {
                commitUpload(stagedFile, file.absolute, upload.totalBytes)
            }
        } finally {
            Files.deleteIfExists(stagedFile)
        }
    }

    // Puts a received upload in place. Runs under the secret write lock of file.
    private fun commitUpload(upload: Path, file: Path, uploadedBytes: Long) {
        validateSecretManagedUpload(file, upload, uploadedBytes)
        file.parent.createDirectories()
        replaceAtomically(upload, file)
        manifests.markForInspection(file)
    }

    private fun validateSecretManagedUpload(file: Path, upload: Path, size: Long) {
        if (!manifests.containsManaged(file)) {
            return
        }
        val content = readEditorContent(upload, size)
        if (!manifests.isSafeEditorReplacement(file, content)) {
            throw RestApiRequestException(
                "Secret-managed editor content no longer identifies every secret safely",
                HttpStatusCode.Conflict,
            )
        }
    }

    // What the file browser may show of file: the file itself, or, if the manifest lists it, its content with
    // placeholders. Read and download both decide here. Runs under the secret read lock of file.
    private fun findVisibleContent(file: Path): VisibleContent {
        return when {
            manifests.containsManaged(file) -> {
                val content = readTextWithinLimit(file)
                val view = SecretFileReconciler.resolve(file, content)
                requirePlaceholderContent(view)
            }

            else -> VisibleContent.Unmanaged
        }
    }

    private fun readEditorContent(upload: Path, size: Long): String {
        if (size > limits.maxTextReadBytes) {
            throw RestApiRequestException("Secret-managed editor content is too large", HttpStatusCode.PayloadTooLarge)
        }
        return try {
            Files.readString(upload, StandardCharsets.UTF_8)
        } catch (error: MalformedInputException) {
            throw RestApiRequestException(
                "Secret-managed editor content must be valid UTF-8",
                HttpStatusCode.BadRequest,
                error,
            )
        }
    }

    private fun readTextWithinLimit(file: Path): String {
        if (Files.size(file) > limits.maxTextReadBytes) {
            throw RestApiRequestException("File is too large to read as text", HttpStatusCode.PayloadTooLarge)
        }
        return file.readText(StandardCharsets.UTF_8)
    }

    /** What the file browser may show of a file. */
    internal sealed interface VisibleContent {

        /** The manifest doesn't list the file, so no materialization wrote secrets into it; it is shown as it is. */
        object Unmanaged : VisibleContent

        /** The manifest lists the file; this is its content with every secret as a placeholder. */
        class WithPlaceholders(
            val content: String,
            val secretReferences: List<SecretFileReference>,
        ) : VisibleContent
    }

    internal companion object {

        /**
         * The placeholder content of a file the manifest lists. Without it, the file is refused with 409: its content
         * may hold materialized secrets, also when the view doesn't say so.
         */
        fun requirePlaceholderContent(view: SecretFileEditorView): VisibleContent.WithPlaceholders {
            val content = view.contentWithPlaceholders
                ?: throw FileBrowserRequestException(
                    "Secret-managed file could not be reconciled safely; refusing to expose its materialized content",
                    HttpStatusCode.Conflict,
                    view.references,
                )
            return VisibleContent.WithPlaceholders(content, view.references)
        }
    }
}

private fun textResponse(
    file: FileBrowserPath,
    content: String,
    secretReferences: List<SecretFileReference>,
): FileBrowserTextResponse {
    return FileBrowserTextResponse(
        root = file.requestedRootId,
        path = file.relativeToRequestedRoot(),
        content = content,
        secretReferences = secretReferences,
    )
}

// Refuses to replace a non-empty file with empty content, so an editor that failed to load a file can't wipe it by
// saving. Chunked uploads need no guard: every chunk holds a byte.
private fun rejectEmptyReplacement(file: Path, uploadedBytes: Long) {
    val existingSize = when {
        file.exists(LinkOption.NOFOLLOW_LINKS) -> Files.size(file)
        else -> 0L
    }
    if (uploadedBytes == 0L && existingSize > 0L) {
        throw RestApiRequestException(
            "Refusing to replace a non-empty file with an empty upload",
            HttpStatusCode.BadRequest,
        )
    }
}
