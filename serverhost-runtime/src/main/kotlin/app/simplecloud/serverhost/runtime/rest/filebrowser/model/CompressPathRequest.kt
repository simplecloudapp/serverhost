package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
data class CompressPathRequest(
    val sourcePath: String,
    val destinationPath: String,
    val replace: Boolean = false,
)
