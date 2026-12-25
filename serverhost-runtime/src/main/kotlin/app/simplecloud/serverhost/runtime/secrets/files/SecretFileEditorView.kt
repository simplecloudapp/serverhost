package app.simplecloud.serverhost.runtime.secrets.files

internal data class SecretFileEditorView(
    val contentWithPlaceholders: String?,
    val references: List<SecretFileReference>,
    val containsManagedSecrets: Boolean,
)
