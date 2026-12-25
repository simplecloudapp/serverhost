package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.file.Path

/**
 * One file of a server directory as the materializer read it, with its manifest records: everything the planner
 * decides on, so that the planner reads no files itself.
 */
internal data class SecretFileSnapshot(
    val serverDirectory: Path,
    val relativePath: Path,
    val file: Path,
    val content: String,
    /** The file's record in [SecretFileManifest.files], if it has one. */
    val manifestRecord: SecretFileRecord?,
    /** The records that may describe the file's content: [SecretFileManifest.recordsOf]. */
    val records: List<SecretFileRecord>,
)
