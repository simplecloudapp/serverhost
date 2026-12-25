package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
data class MovePathRequest(
    val sourcePath: String,
    val destinationPath: String,
)
