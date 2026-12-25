package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
data class ChunkUploadResponse(
    val root: String,
    val path: String,
    val uploadId: String,
    val bytesWritten: Long,
    val totalBytes: Long,
    val complete: Boolean,
    val entry: FileBrowserEntry? = null,
)
