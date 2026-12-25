package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import app.simplecloud.serverhost.runtime.secrets.files.SecretFileReference
import kotlinx.serialization.Serializable

@Serializable
data class FileBrowserTextResponse(
    val root: String,
    val path: String,
    /** Editor-safe content. Recorded secret values are restored to their placeholders. */
    val content: String,
    /** Identity and reconciliation status for every known secret occurrence. */
    val secretReferences: List<SecretFileReference> = emptyList(),
)
