package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
data class DecompressPathRequest(
    val sourcePath: String,
    val destinationPath: String,
    val replace: Boolean = false,
)
