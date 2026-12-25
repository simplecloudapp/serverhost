package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
data class FileBrowserRootsResponse(
    val roots: List<FileBrowserRoot>,
)
