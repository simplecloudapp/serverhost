package app.simplecloud.serverhost.runtime.test

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPOutputStream

/** A file of a test `.tar.gz` with its Unix [mode], or a symbolic link to [linkTarget]. */
class TarFile(val name: String, val content: String, val mode: Int, val linkTarget: String? = null)

/** Unix modes of test archive entries. */
const val EXECUTABLE_MODE = 0b111_101_101
const val READABLE_MODE = 0b110_100_100

/** Writes [files] as a `.tar.gz` to [archive], replacing it, and returns [archive]. */
fun writeTarGz(archive: Path, vararg files: TarFile): Path {
    val output = Files.newOutputStream(archive)
    val compressed = GZIPOutputStream(output)
    TarArchiveOutputStream(compressed).use { tar ->
        for (file in files) {
            putTarFile(tar, file)
        }
    }
    return archive
}

private fun putTarFile(tar: TarArchiveOutputStream, file: TarFile) {
    val bytes = file.content.toByteArray()
    val entry = when (file.linkTarget) {
        null -> TarArchiveEntry(file.name, true)
        else -> TarArchiveEntry(file.name, TarConstants.LF_SYMLINK, true)
    }
    entry.mode = file.mode
    file.linkTarget?.let { target -> entry.linkName = target }
    if (file.linkTarget == null) entry.size = bytes.size.toLong()
    tar.putArchiveEntry(entry)
    if (file.linkTarget == null) tar.write(bytes)
    tar.closeArchiveEntry()
}
