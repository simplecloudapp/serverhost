package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.secrets.files.SecretFileReference
import kotlinx.serialization.Serializable

@Serializable
data class FileBrowserErrorResponse(
    val error: String,
    val secretReferences: List<SecretFileReference> = emptyList(),
)
