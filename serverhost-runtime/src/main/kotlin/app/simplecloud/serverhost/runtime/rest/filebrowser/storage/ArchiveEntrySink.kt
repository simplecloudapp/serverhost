package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.shared.archive.ArchiveType
import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveOutputStream
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.compressors.CompressorStreamFactory
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.outputStream

/**
 * Where compress puts the entries of a directory or of a single file. Each archive library writes entries its own way;
 * this gives compress, which walks a directory or adds one file, the same view of all of them. Closing it completes the
 * archive.
 *
 * Files are opened without following symbolic links (`O_NOFOLLOW` on Linux and macOS): a link swapped in after compress
 * checked the path fails to open, and the compress fails, instead of adding the file the link points to.
 */
internal abstract class ArchiveEntrySink : Closeable {

    abstract fun putEmptyDirectory(directory: Path, name: String)

    abstract fun putFile(file: Path, name: String)

    private class StreamEntrySink<E : ArchiveEntry>(private val output: ArchiveOutputStream<E>) : ArchiveEntrySink() {

        override fun putEmptyDirectory(directory: Path, name: String) {
            val entry = output.createArchiveEntry(directory, "$name/")
            output.putArchiveEntry(entry)
            output.closeArchiveEntry()
        }

        override fun putFile(file: Path, name: String) {
            Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { content ->
                val entry = output.createArchiveEntry(file, name, LinkOption.NOFOLLOW_LINKS)
                output.putArchiveEntry(entry)
                content.transferTo(output)
                output.closeArchiveEntry()
            }
        }

        override fun close() = output.close()
    }

    private class SevenZEntrySink(private val output: SevenZOutputFile) : ArchiveEntrySink() {

        override fun putEmptyDirectory(directory: Path, name: String) {
            val entry = output.createArchiveEntry(directory, name)
            entry.hasWindowsAttributes = true
            entry.windowsAttributes = SEVEN_Z_DIRECTORY_ATTRIBUTES
            output.putArchiveEntry(entry)
            output.closeArchiveEntry()
        }

        override fun putFile(file: Path, name: String) {
            Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { content ->
                val entry = output.createArchiveEntry(file, name, LinkOption.NOFOLLOW_LINKS)
                entry.hasWindowsAttributes = true
                entry.windowsAttributes = SEVEN_Z_FILE_ATTRIBUTES
                output.putArchiveEntry(entry)
                output.write(content)
                output.closeArchiveEntry()
            }
        }

        override fun close() = output.close()
    }

    companion object {
        // The Windows attributes 7-Zip gives directories and files.
        private const val SEVEN_Z_DIRECTORY_ATTRIBUTES = 0x10
        private const val SEVEN_Z_FILE_ATTRIBUTES = 0x20

        /** Creates [archive] as an archive of [type]. */
        fun create(archive: Path, type: ArchiveType): ArchiveEntrySink {
            return when (type.container) {
                ArchiveType.Container.ZIP -> StreamEntrySink(ZipArchiveOutputStream(archive.outputStream()))
                ArchiveType.Container.SEVEN_Z -> SevenZEntrySink(SevenZOutputFile(archive.toFile()))
                ArchiveType.Container.TAR -> createTar(archive, type.compressor)
            }
        }

        // Opening the compressor stream writes its header, so the file is closed if that fails.
        private fun createTar(archive: Path, compressor: String?): ArchiveEntrySink {
            val file = archive.outputStream()
            try {
                val tar = TarArchiveOutputStream(openCompressedOutput(file, compressor))
                // Long names as PAX headers, which every tar reader understands.
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                return StreamEntrySink(tar)
            } catch (error: IOException) {
                file.close()
                throw error
            }
        }

        private fun openCompressedOutput(output: OutputStream, compressor: String?): OutputStream {
            return when (compressor) {
                null -> output
                else -> CompressorStreamFactory().createCompressorOutputStream(compressor, output)
            }
        }
    }
}
