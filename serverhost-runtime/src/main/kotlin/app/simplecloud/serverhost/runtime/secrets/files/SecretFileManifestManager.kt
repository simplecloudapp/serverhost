package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.workflows.util.SecretPlaceholderDetector
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Keeps the secret manifests up to date with what the file browser does to the files: uploads, edits, deletions and
 * moves. Each change holds the server directory's write lock, so that it doesn't interleave with a materialization.
 */
internal class SecretFileManifestManager(
    private val accessCoordinator: SecretFileAccessCoordinator,
) {

    /** Adds [file] to its server's manifest if it holds placeholders, with the record of its new content. */
    fun markForInspection(file: Path) {
        val normalizedFile = file.toAbsolutePath().normalize()
        val serverDirectory = SecretFileManifestStore.findServerDirectory(normalizedFile) ?: return
        val content = readContentWithPlaceholders(normalizedFile) ?: return
        val relativeFile = SecretFilePathPolicy.relative(serverDirectory, normalizedFile) ?: return
        update(serverDirectory) { manifest -> recordEditorContent(manifest, relativeFile, content) }
    }

    // The content of file if it is a text file with a placeholder. The detector streams the file, so a large file
    // without one is never read into memory; the content of a file it flags is parsed for complete placeholders.
    private fun readContentWithPlaceholders(file: Path): String? {
        val mayHoldPlaceholders = Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) &&
            SecretPlaceholderDetector.shouldInspect(file)
        if (!mayHoldPlaceholders) return null

        val content = try {
            readIfPlaceholderPrefixFound(file)
        } catch (_: IOException) {
            null
        }
        val holdsPlaceholders = content != null && SecretExpressions.pattern.containsMatchIn(content)
        return when {
            holdsPlaceholders -> content
            else -> null
        }
    }

    private fun readIfPlaceholderPrefixFound(file: Path): String? = when {
        SecretPlaceholderDetector.contains(file) -> Files.readString(file, StandardCharsets.UTF_8)
        else -> null
    }

    // A file without records gets an empty one; the next materialization fills it in. A file with records keeps them
    // unless the content still identifies every secret of one of them.
    private fun recordEditorContent(
        manifest: SecretFileManifest,
        relativeFile: Path,
        content: String,
    ): SecretFileManifest {
        val records = manifest.recordsOf(relativeFile)
        val editorRecord = when {
            records.isEmpty() -> SecretFileRecord()
            else -> records.firstNotNullOfOrNull { record -> SecretFileEditorReplacement.resolve(content, record) }
        }
        return when (editorRecord) {
            null -> manifest

            else -> manifest.copy(
                files = manifest.files + (relativeFile to editorRecord),
                recordsBeforeWrite = manifest.recordsBeforeWrite - relativeFile,
            )
        }
    }

    /** Removes [file], or every file below it, from its server's manifest; also completes a staged move. */
    fun remove(file: Path) {
        val normalizedFile = file.toAbsolutePath().normalize()
        val serverDirectory = SecretFileManifestStore.findServerDirectory(normalizedFile) ?: return
        val relativeFile = SecretFilePathPolicy.relative(serverDirectory, normalizedFile) ?: return
        update(serverDirectory) { manifest -> withoutRecordsBelow(manifest, relativeFile) }
    }

    private fun withoutRecordsBelow(manifest: SecretFileManifest, relativePath: Path): SecretFileManifest =
        manifest.copy(
            files = manifest.files.without(relativePath),
            recordsBeforeWrite = manifest.recordsBeforeWrite.without(relativePath),
        )

    fun containsManaged(file: Path): Boolean {
        val normalizedFile = file.toAbsolutePath().normalize()
        val serverDirectory = SecretFileManifestStore.findServerDirectory(normalizedFile) ?: return false
        val relativeFile = SecretFilePathPolicy.relative(serverDirectory, normalizedFile) ?: return false
        return accessCoordinator.read(serverDirectory) {
            val manifest = SecretFileManifestStore.load(serverDirectory)
            relativeFile in manifest.files || relativeFile in manifest.recordsBeforeWrite
        }
    }

    /**
     * Whether [path], or anything below it, is a secret-managed file. Only paths inside a server folder can be: it is
     * false for a server folder itself and for the folders above one, such as its group folder.
     */
    fun containsManagedDescendant(path: Path): Boolean {
        val normalizedPath = path.toAbsolutePath().normalize()
        val serverDirectory = SecretFileManifestStore.findServerDirectory(normalizedPath) ?: return false
        val relativePath = SecretFilePathPolicy.relative(serverDirectory, normalizedPath) ?: return false
        return accessCoordinator.read(serverDirectory) {
            val manifest = SecretFileManifestStore.load(serverDirectory)
            val managedFiles = manifest.files.below(relativePath)
            val managedFilesBeforeWrite = manifest.recordsBeforeWrite.below(relativePath)
            managedFiles.isNotEmpty() || managedFilesBeforeWrite.isNotEmpty()
        }
    }

    fun isSafeEditorReplacement(file: Path, content: String): Boolean {
        val normalizedFile = file.toAbsolutePath().normalize()
        val serverDirectory = SecretFileManifestStore.findServerDirectory(normalizedFile) ?: return true
        val relativeFile = SecretFilePathPolicy.relative(serverDirectory, normalizedFile) ?: return true
        return accessCoordinator.read(serverDirectory) {
            val manifest = SecretFileManifestStore.load(serverDirectory)
            val records = manifest.recordsOf(relativeFile)
            records.isEmpty() || records.any { record -> SecretFileEditorReplacement.resolve(content, record) != null }
        }
    }

    fun stageMove(source: Path, destination: Path): Boolean {
        val normalizedSource = source.toAbsolutePath().normalize()
        val normalizedDestination = destination.toAbsolutePath().normalize()
        val sourceServer = SecretFileManifestStore.findServerDirectory(normalizedSource) ?: return false
        val relativeSource = SecretFilePathPolicy.relative(sourceServer, normalizedSource) ?: return false
        val destinationServer = SecretFileManifestStore.findServerDirectory(normalizedDestination)
            ?: throw IllegalArgumentException(
                "A secret-managed path cannot be moved outside a server with a secret manifest",
            )
        val relativeDestination = SecretFilePathPolicy.relative(destinationServer, normalizedDestination)
            ?: throw IllegalArgumentException("Secret-managed move destination is invalid")
        return accessCoordinator.write(listOf(sourceServer, destinationServer)) {
            copyRecordsToDestination(sourceServer, relativeSource, destinationServer, relativeDestination)
        }
    }

    // Copies the records of relativeSource and everything below it to the destination server's manifest; false,
    // saving nothing, if there are none. Runs under the write locks of both server directories.
    private fun copyRecordsToDestination(
        sourceServer: Path,
        relativeSource: Path,
        destinationServer: Path,
        relativeDestination: Path,
    ): Boolean {
        val sourceManifest = SecretFileManifestStore.load(sourceServer)
        val recordsToMove = sourceManifest.files.below(relativeSource)
        val recordsBeforeWriteToMove = sourceManifest.recordsBeforeWrite.below(relativeSource)
        if (recordsToMove.isEmpty() && recordsBeforeWriteToMove.isEmpty()) return false

        val destinationManifest = SecretFileManifestStore.load(destinationServer)
        SecretFileManifestStore.save(
            destinationServer,
            destinationManifest.copy(
                files = moveRecords(
                    destinationManifest.files,
                    recordsToMove,
                    relativeSource,
                    relativeDestination,
                ),
                recordsBeforeWrite = moveRecords(
                    destinationManifest.recordsBeforeWrite,
                    recordsBeforeWriteToMove,
                    relativeSource,
                    relativeDestination,
                ),
            ),
        )
        return true
    }

    fun requestDiscovery(path: Path) {
        val serverDirectory = SecretFileManifestStore.findServerDirectory(path.toAbsolutePath().normalize()) ?: return
        update(serverDirectory) { manifest -> manifest.copy(discoveryRequired = true) }
    }

    private fun update(serverDirectory: Path, transform: (SecretFileManifest) -> SecretFileManifest) {
        accessCoordinator.write(serverDirectory) {
            SecretFileManifestStore.save(serverDirectory, transform(SecretFileManifestStore.load(serverDirectory)))
        }
    }

    private fun moveRecords(
        destinationRecords: Map<Path, SecretFileRecord>,
        sourceRecords: Map<Path, SecretFileRecord>,
        relativeSource: Path,
        relativeDestination: Path,
    ): Map<Path, SecretFileRecord> {
        return destinationRecords + sourceRecords.map { (path, record) ->
            relativeDestination.resolve(relativeSource.relativize(path)).normalize() to record
        }
    }

    private fun Map<Path, SecretFileRecord>.below(path: Path): Map<Path, SecretFileRecord> =
        filterKeys { candidate -> candidate == path || candidate.startsWith(path) }

    private fun Map<Path, SecretFileRecord>.without(path: Path): Map<Path, SecretFileRecord> =
        filterKeys { candidate -> candidate != path && !candidate.startsWith(path) }
}
