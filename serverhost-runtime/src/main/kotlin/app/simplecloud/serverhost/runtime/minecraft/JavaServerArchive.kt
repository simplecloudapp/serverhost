package app.simplecloud.serverhost.runtime.minecraft

import app.simplecloud.serverhost.shared.archive.ArchiveType
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.relativeTo
import kotlin.io.path.walk

/**
 * A Java server shipped as a `.zip` of its installed files, such as NeoForge's builds. Only its `libraries` folder is
 * unpacked, which holds the argument file that starts it. The `server.jar` beside that folder is left out: it only
 * starts a second JVM with the same argument file.
 */
internal object JavaServerArchive {

    private const val LIBRARIES_FOLDER = "libraries/"

    /** The argument file for Linux and macOS, which NeoForge's own `run.sh` passes to `java` too. */
    private const val ARGUMENT_FILE_NAME = "unix_args.txt"

    /** Whether the file name [path] ends in `.zip`. */
    fun isArchive(path: Path): Boolean = ArchiveType.fromFileName(path) == ArchiveType.ZIP

    /**
     * Unpacks the `libraries` folder of [archive] into the new folder [directory]. An archive with an entry in
     * that folder that leads out of [directory], or without exactly one argument file, is refused.
     */
    fun unpack(archive: Path, directory: Path) {
        Files.createDirectories(directory)
        ZipFile(archive.toFile()).use { zip ->
            for (entry in zip.entries()) {
                val isLibrary = !entry.isDirectory && entry.name.startsWith(LIBRARIES_FOLDER)
                if (isLibrary) unpackEntry(zip, entry, directory)
            }
        }
        // Checked here too, so the caller can refuse the archive before it moves the folder into place.
        read(directory)
    }

    /** The server unpacked into [directory]: its one argument file, and its other files. */
    fun read(directory: Path): UnpackedJavaServer {
        val files = directory.walk()
        val filesByName = files.associateBy { file -> file.relativeTo(directory).invariantSeparatorsPathString }
        val argumentFileNames = filesByName.keys.filter { name -> name.endsWith("/$ARGUMENT_FILE_NAME") }
        require(argumentFileNames.size == 1) {
            "A Java server archive must hold exactly one $ARGUMENT_FILE_NAME in $LIBRARIES_FOLDER, found " +
                "$argumentFileNames"
        }
        val argumentFileName = argumentFileNames.single()
        val argumentFile = filesByName.getValue(argumentFileName)
        return UnpackedJavaServer(argumentFileName, argumentFile, filesByName - argumentFileName)
    }

    private fun unpackEntry(zip: ZipFile, entry: ZipEntry, directory: Path) {
        val target = directory.resolve(entry.name).normalize()
        require(target.startsWith(directory.normalize())) {
            "A server archive has an entry outside of its folder: ${entry.name}"
        }
        Files.createDirectories(target.parent)
        zip.getInputStream(entry).use { content -> Files.copy(content, target) }
    }
}
