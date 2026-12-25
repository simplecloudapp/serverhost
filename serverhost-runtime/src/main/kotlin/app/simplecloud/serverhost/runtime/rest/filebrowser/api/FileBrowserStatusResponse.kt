package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import kotlinx.serialization.Serializable

@Serializable
data class FileBrowserStatusResponse(
    val status: String,
    val service: String,
    val version: String,
    val time: String,
)
