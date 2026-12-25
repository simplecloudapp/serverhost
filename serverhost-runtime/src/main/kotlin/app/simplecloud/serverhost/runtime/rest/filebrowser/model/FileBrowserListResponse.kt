package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
data class FileBrowserListResponse(
    val root: String,
    val path: String,
    val entries: List<FileBrowserEntry>,
    val depth: Int? = null,
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
    val snapshotId: String? = null,
    val totalEntries: Int? = null,
)
