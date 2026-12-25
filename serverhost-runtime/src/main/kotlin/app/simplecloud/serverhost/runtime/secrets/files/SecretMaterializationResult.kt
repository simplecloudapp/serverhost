package app.simplecloud.serverhost.runtime.secrets.files

internal data class SecretMaterializationResult(
    val serverDirectoryFound: Boolean,
    val managedFiles: Int = 0,
    val filesDiscovered: Int = 0,
    val filesWritten: Int = 0,
    val filesUnchanged: Int = 0,
    val substitutions: Int = 0,
)
