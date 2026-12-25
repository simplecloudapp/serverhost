package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileManifestManager
import app.simplecloud.serverhost.shared.files.replaceAtomically
import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Moves extracted entries from their staging directory into the destination. Every entry is checked against what the
 * destination holds before the first one moves, so a conflict refuses the archive and changes nothing.
 */
internal class ExtractedEntryPlacer(
    private val manifests: SecretFileManifestManager,
) {

    /**
     * Moves what [staging] holds into [destination], creating it if needed. A file that exists in [destination] is
     * replaced if [replace] is set and kept otherwise. A move that fails part-way removes the entries this added, and
     * [destination] if this created it; files it already replaced keep the archive's content, because their old
     * content is gone.
     */
    fun place(staging: Path, destination: Path, replace: Boolean) {
        val placements = planPlacements(staging, destination, replace)
        val createdDestination = createMissingDirectories(destination)
        val addedPaths = AtomicReference(listOfNotNull(createdDestination))
        try {
            for (placement in placements) {
                when (placement) {
                    is Placement.Addition -> {
                        Files.move(placement.staged, placement.target)
                        addedPaths.set(addedPaths.get() + placement.target)
                    }

                    is Placement.Replacement -> replaceAtomically(placement.staged, placement.target)
                }
            }
        } catch (error: IOException) {
            removeAddedPaths(addedPaths.get(), error)
            throw error
        }
    }

    private fun planPlacements(stagedDirectory: Path, targetDirectory: Path, replace: Boolean): List<Placement> {
        val stagedEntries = Files.list(stagedDirectory).use { entries -> entries.toList() }
        return buildList {
            for (staged in stagedEntries) {
                val target = targetDirectory.resolve(staged.fileName.toString())
                addAll(planPlacement(staged, target, replace))
            }
        }
    }

    private fun planPlacement(staged: Path, target: Path, replace: Boolean): List<Placement> {
        val stagedIsDirectory = staged.isDirectory(LinkOption.NOFOLLOW_LINKS)
        val targetExists = target.exists(LinkOption.NOFOLLOW_LINKS)
        val targetIsDirectory = target.isDirectory(LinkOption.NOFOLLOW_LINKS)
        val conflict = when {
            !targetExists -> null
            stagedIsDirectory && !targetIsDirectory -> "Archive entry conflicts with a file"
            !stagedIsDirectory && targetIsDirectory -> "Archive entry conflicts with a directory"
            else -> null
        }
        if (conflict != null) {
            throw RestApiRequestException(conflict, HttpStatusCode.Conflict)
        }
        return when {
            !targetExists -> listOf(Placement.Addition(staged, target))
            stagedIsDirectory -> planPlacements(staged, target, replace)
            replace -> listOf(planReplacement(staged, target))
            else -> emptyList()
        }
    }

    // Like an upload, an extraction must not overwrite a file whose secrets the manifest tracks.
    private fun planReplacement(staged: Path, target: Path): Placement {
        if (manifests.containsManaged(target)) {
            throw RestApiRequestException("Archive entry would replace a secret-managed file", HttpStatusCode.Conflict)
        }
        return Placement.Replacement(staged, target)
    }

    // The topmost directory this creates on the way to directory, or null if directory exists.
    private fun createMissingDirectories(directory: Path): Path? {
        val topmostMissing = findTopmostMissingDirectory(directory)
        directory.createDirectories()
        return topmostMissing
    }

    // The topmost of directory and its parents that doesn't exist, or null if directory exists.
    private fun findTopmostMissingDirectory(directory: Path): Path? {
        val directoryAndParents = generateSequence(directory) { current -> current.parent }
        val missing = directoryAndParents.takeWhile { current -> !current.exists(LinkOption.NOFOLLOW_LINKS) }
        return missing.lastOrNull()
    }

    private fun removeAddedPaths(addedPaths: List<Path>, placementError: IOException) {
        for (addedPath in addedPaths.asReversed()) {
            try {
                deleteRecursively(addedPath)
            } catch (cleanupError: IOException) {
                placementError.addSuppressed(cleanupError)
            }
        }
    }

    private sealed interface Placement {

        /** Moves [staged] to [target], which doesn't exist. */
        class Addition(val staged: Path, val target: Path) : Placement

        /** Replaces the file [target] with [staged]. */
        class Replacement(val staged: Path, val target: Path) : Placement
    }
}
