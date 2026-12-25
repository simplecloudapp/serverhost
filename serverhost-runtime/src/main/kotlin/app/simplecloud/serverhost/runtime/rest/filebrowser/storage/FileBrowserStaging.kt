package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * The staging files and directories the file browser writes next to a target before it moves them into place. Their
 * names are reserved (see [ConfiguredFileBrowserRoot.isReservedComponent]): listings hide them, and requests can't
 * create, move or delete them. They don't protect the directory they are in: it can still be deleted, moved and
 * compressed (see [ConfiguredFileBrowserRoot.rejectProtectedDescendants]).
 *
 * A serverhost that stopped while staging leaves them behind, so the leftovers in a directory are removed before
 * staging there again. Each name carries the ID of this serverhost run, so that what another request of this run is
 * still staging is never taken for a leftover.
 */
internal object FileBrowserStaging {

    private val RUN_ID = UUID.randomUUID().toString()

    private const val RUN_ID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"

    private const val FILE_SUFFIX = ".tmp"

    private const val EXTRACT_DIRECTORY_PREFIX = ".extract-"

    // Exactly the names the serverhost writes or wrote; Files.createTempFile and createTempDirectory put digits between
    // the prefix and the suffix.
    private val STAGING_NAMES = listOf(
        // Written now, with the ID of the run: upload and compress staging files, and extract staging directories. No
        // released version wrote these.
        Regex("""\.upload-$RUN_ID_PATTERN-[0-9]+\.tmp"""),
        Regex("""\.compress-$RUN_ID_PATTERN-[0-9]+\.tmp"""),
        Regex("""\.extract-$RUN_ID_PATTERN-[0-9]+"""),
        // Without a run ID: the upload staging files that FileBrowserService wrote before 94ba54d, the compress staging
        // files that it wrote from d16b745 until 94ba54d (releases 0.0.1-beta.69 to 0.0.1-beta.84), and the extract
        // staging files that it wrote in the released versions.
        Regex("""\.upload-[0-9]+\.tmp"""),
        Regex("""\.archive-[0-9]+\.tmp"""),
        Regex("""\.extract-[0-9]+\.tmp"""),
    )

    /**
     * Whether [name] is a staging file's or directory's name, of this run or an earlier one. Only the exact names the
     * serverhost writes or wrote count, so a plugin's file such as `.upload-queue.json` doesn't.
     */
    fun isStagingName(name: String): Boolean {
        return STAGING_NAMES.any { stagingName -> stagingName.matches(name) }
    }

    /** Removes the leftover staging entries in [directory] and creates a new staging file of [kind] there. */
    fun removeLeftoversAndCreateFile(directory: Path, kind: StagingFileKind): Path {
        removeLeftovers(directory)
        return Files.createTempFile(directory, namePrefix(kind.prefix), FILE_SUFFIX)
    }

    /** Removes the leftover staging entries in [directory] and creates a new extract staging directory there. */
    fun removeLeftoversAndCreateDirectory(directory: Path): Path {
        removeLeftovers(directory)
        return Files.createTempDirectory(directory, namePrefix(EXTRACT_DIRECTORY_PREFIX))
    }

    private fun namePrefix(kindPrefix: String): String = "$kindPrefix$RUN_ID-"

    private fun removeLeftovers(directory: Path) {
        val leftovers = Files.list(directory).use { entries -> entries.filter(::isLeftover).toList() }
        for (leftover in leftovers) {
            deleteRecursively(leftover)
        }
    }

    private fun isLeftover(entry: Path): Boolean {
        val name = entry.fileName.toString()
        return isStagingName(name) && !isOfThisRun(name)
    }

    private fun isOfThisRun(name: String): Boolean {
        val fileOfThisRun = StagingFileKind.entries.any { kind -> name.startsWith(namePrefix(kind.prefix)) }
        val directoryOfThisRun = name.startsWith(namePrefix(EXTRACT_DIRECTORY_PREFIX))
        return fileOfThisRun || directoryOfThisRun
    }
}
