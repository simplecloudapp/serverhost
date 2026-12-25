package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
data class FileBrowserEntry(
    val name: String,
    val path: String,
    val type: FileBrowserEntryType,
    val size: Long? = null,
    val modifiedAt: String? = null,
)
