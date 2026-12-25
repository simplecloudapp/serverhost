package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.file.Path

internal data class SecretMaterializationPlan(
    val serverDirectory: Path,
    val relativePath: Path,
    val file: Path,
    val currentContent: String,
    val materializedContent: String,
    val substitutions: Int,
    val record: SecretFileRecord,
    /** The record that describes [currentContent], kept in the manifest until [materializedContent] is written. */
    val recordBeforeWrite: SecretFileRecord?,
    /** Whether the manifest keeps the file even if its new record locates nothing, because it listed it before. */
    val retainWhenUnresolved: Boolean,
)
