package app.simplecloud.serverhost.runtime.minecraft

import app.simplecloud.serverhost.shared.archive.ArchiveType
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.io.path.inputStream
import kotlin.io.path.listDirectoryEntries

/**
 * A server binary shipped as a `.tar.gz`, such as Calcite's builds. Only its executable file and its shared libraries
 * are unpacked, because [read] takes every file that is no library as the executable.
 */
internal object BinaryArchive {

    private const val EXECUTABLE_BITS = 0b001_001_001
    private val LIBRARY_NAME = Regex(""".+\.(so(\.\d+)*|dylib)""")

    /** Whether the file name [path] ends in `.tar.gz` or `.tgz`. */
    fun isArchive(path: Path): Boolean {
        val type = ArchiveType.fromFileName(path)
        return type != null && type.isSameFormat(ArchiveType.TAR_GZ)
    }

    /**
     * Unpacks the files of [archive] that lie at its top or one folder deep, such as `calcite/calcite`, and are a
     * library by name or executable, into the new folder [directory]. The rest is left out, such as notices and the
     * debug symbols of Calcite's macOS build. A link in their place is refused, and so is an archive without exactly
     * one executable file besides its libraries.
     */
    fun unpack(archive: Path, directory: Path) {
        Files.createDirectories(directory)
        val compressed = archive.inputStream().buffered()
        val decompressed = GZIPInputStream(compressed)
        TarArchiveInputStream(decompressed).use { tar ->
            val entries = generateSequence { tar.nextEntry }
            for (entry in entries) {
                unpackEntry(tar, entry, directory)
            }
        }
        // Checked here too, so the caller can refuse the archive before it moves the folder into place.
        read(directory)
    }

    /** The binary unpacked into [directory]: its one file that is no library, and its libraries. */
    fun read(directory: Path): ServerBinary {
        val files = directory.listDirectoryEntries().sorted()
        val (libraries, executables) = files.partition { file -> isLibrary(file.fileName.toString()) }
        require(executables.size == 1) {
            "A server archive must hold exactly one executable file, found ${executables.map { it.fileName }}"
        }
        return ServerBinary(executables.single(), libraries)
    }

    // Writes the current entry of [tar] into [directory] if it is one of the files [unpack] keeps.
    private fun unpackEntry(tar: TarArchiveInputStream, entry: TarArchiveEntry, directory: Path) {
        val name = fileNameInArchive(entry.name)
        if (name != null && isKept(entry, name)) {
            val link = entry.isSymbolicLink || entry.isLink
            require(!link) { "A server archive has a link in place of a file it needs: ${entry.name}" }
            Files.copy(tar, directory.resolve(name))
        }
    }

    // Libraries are told apart by name: some archives mark them executable too.
    private fun isKept(entry: TarArchiveEntry, name: String): Boolean {
        val executable = (entry.mode and EXECUTABLE_BITS) != 0
        return !entry.isDirectory && (isLibrary(name) || executable)
    }

    private fun isLibrary(fileName: String): Boolean = LIBRARY_NAME.matches(fileName)

    // The entry's file name, if it lies at the top of the archive or one folder deep.
    private fun fileNameInArchive(entryName: String): String? {
        val relativeName = entryName.removePrefix("./")
        val parts = relativeName.split('/').filter { it.isNotEmpty() }
        val withinOneFolder = parts.size <= 2 && parts.none { it == "." || it == ".." }
        val name = parts.lastOrNull()
        return when {
            withinOneFolder -> name
            else -> null
        }
    }
}
