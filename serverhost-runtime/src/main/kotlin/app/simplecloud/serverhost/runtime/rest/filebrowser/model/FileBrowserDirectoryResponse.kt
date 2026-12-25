package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A directory as the file browser names it: a root ID and the path below that root. The serial name keeps the OpenAPI
 * schema name this response had before it was renamed, so that clients generated from the document keep their type;
 * the JSON doesn't contain it.
 */
@Serializable
@SerialName("ServerRunningDirectoryResponse")
data class FileBrowserDirectoryResponse(
    val root: String,
    val path: String,
)
