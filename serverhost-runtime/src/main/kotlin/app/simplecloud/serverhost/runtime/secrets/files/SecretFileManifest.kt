package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.file.Path

/**
 * The secret-managed files of one server directory, by path relative to it. It is saved in the server directory (see
 * [SecretFileManifestStore]), so that it survives a serverhost restart or update.
 *
 * Its fingerprints are plain SHA-256 hashes, without a salt. That is fine for the values in the files: the manifest
 * sits in the same server directory as the files with the decrypted values, so their hashes reveal nothing that
 * someone who can read it can't read in those files. A record can still hold the hash of a value that has left its
 * file, such as the binding of a value someone changed in the file afterwards; with it, a reader of the manifest can
 * check a guess of that old value.
 */
internal data class SecretFileManifest(
    val files: Map<Path, SecretFileRecord> = emptyMap(),
    /**
     * The records of files as they were before the materializer's last write, kept until that write is complete. If
     * the write is interrupted, a file it didn't get to still has its old content, which only these records describe.
     */
    val recordsBeforeWrite: Map<Path, SecretFileRecord> = emptyMap(),
    /** Whether the next materialization must scan the server directory for files with placeholders. */
    val discoveryRequired: Boolean = false,
) {
    /** The records that may describe the content of the file at [relativePath]. */
    fun recordsOf(relativePath: Path): List<SecretFileRecord> =
        listOfNotNull(files[relativePath], recordsBeforeWrite[relativePath]).distinct()
}
