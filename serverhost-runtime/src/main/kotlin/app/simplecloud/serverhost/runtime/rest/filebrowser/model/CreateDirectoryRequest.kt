package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
data class CreateDirectoryRequest(
    val path: String,
)
