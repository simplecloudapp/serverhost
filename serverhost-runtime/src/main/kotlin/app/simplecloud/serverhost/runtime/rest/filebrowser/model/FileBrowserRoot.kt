package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
data class FileBrowserRoot(
    val id: String,
    val path: String,
)
