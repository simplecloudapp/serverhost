package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.shared.archive.ArchiveType
import io.ktor.http.HttpStatusCode
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.CompressorStreamFactory
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.inputStream

/**
 * The entries of an archive, read one after another. Each archive library reads entries its own way; this gives the
 * one extraction loop the same view of all of them.
 */
internal abstract class ArchiveEntrySource : Closeable {

    /** The next entry, or null after the last. Refuses an entry the file browser can't extract safely. */
    abstract fun nextEntry(): Entry?

    /** Reads data of the current entry into [buffer] and returns how many bytes it read, or -1 at its end. */
    abstract fun read(buffer: ByteArray): Int

    class Entry(
        val name: String,
        val kind: EntryKind,
        /** The size the archive records, or a negative number if it records none. */
        val size: Long,
    )

    enum class EntryKind {
        FILE,
        DIRECTORY,

        /** A 7z anti-item, which marks a path as deleted in an update archive; extraction skips it. */
        DELETION,
    }

    private class SevenZEntrySource(private val sevenZ: SevenZFile) : ArchiveEntrySource() {

        override fun nextEntry(): Entry? {
            val entry = sevenZ.nextEntry ?: return null
            val kind = when {
                entry.isAntiItem -> EntryKind.DELETION
                entry.isDirectory -> EntryKind.DIRECTORY
                else -> EntryKind.FILE
            }
            return Entry(entry.name, kind, entry.size)
        }

        override fun read(buffer: ByteArray): Int = sevenZ.read(buffer)

        override fun close() = sevenZ.close()
    }

    // Reads the central directory, so a file that isn't a zip archive is refused instead of read as an empty one.
    private class ZipEntrySource(private val zip: ZipFile) : ArchiveEntrySource() {

        private val entries = zip.entries
        private val currentData = AtomicReference<InputStream?>(null)

        override fun nextEntry(): Entry? {
            closeCurrentData()
            if (!entries.hasMoreElements()) {
                return null
            }
            val entry = entries.nextElement()
            if (!zip.canReadEntryData(entry)) {
                throw RestApiRequestException("Archive entry cannot be read", HttpStatusCode.BadRequest)
            }
            if (entry.isUnixSymlink) {
                throw RestApiRequestException("Archive links are not supported", HttpStatusCode.Forbidden)
            }
            val kind = when {
                entry.isDirectory -> EntryKind.DIRECTORY
                else -> EntryKind.FILE
            }
            currentData.set(zip.getInputStream(entry))
            return Entry(entry.name, kind, entry.size)
        }

        override fun read(buffer: ByteArray): Int {
            val data = currentData.get() ?: return -1
            return data.read(buffer)
        }

        override fun close() {
            closeCurrentData()
            zip.close()
        }

        private fun closeCurrentData() {
            val data = currentData.getAndSet(null)
            data?.close()
        }
    }

    private class TarEntrySource(private val tar: TarArchiveInputStream) : ArchiveEntrySource() {

        override fun nextEntry(): Entry? {
            val entry = tar.nextEntry ?: return null
            if (!tar.canReadEntryData(entry)) {
                throw RestApiRequestException("Archive entry cannot be read", HttpStatusCode.BadRequest)
            }
            if (entry.isSymbolicLink || entry.isLink) {
                throw RestApiRequestException("Archive links are not supported", HttpStatusCode.Forbidden)
            }
            val kind = when {
                entry.isDirectory -> EntryKind.DIRECTORY
                else -> EntryKind.FILE
            }
            return Entry(entry.name, kind, entry.size)
        }

        override fun read(buffer: ByteArray): Int = tar.read(buffer)

        override fun close() = tar.close()
    }

    companion object {

        /** Opens [archive] as an archive of [type]; decompressing it may use at most [memoryLimitKiB]. */
        fun open(archive: Path, type: ArchiveType, memoryLimitKiB: Int): ArchiveEntrySource {
            return when (type.container) {
                ArchiveType.Container.ZIP -> ZipEntrySource(ZipFile.builder().setPath(archive).get())
                ArchiveType.Container.SEVEN_Z -> openSevenZ(archive, memoryLimitKiB)
                ArchiveType.Container.TAR -> openTar(archive, type.compressor, memoryLimitKiB)
            }
        }

        private fun openSevenZ(archive: Path, memoryLimitKiB: Int): ArchiveEntrySource {
            val sevenZ = SevenZFile.builder()
                .setPath(archive)
                .setMaxMemoryLimitKiB(memoryLimitKiB)
                .get()
            return SevenZEntrySource(sevenZ)
        }

        // Opening the compressor stream reads its header, so the file is closed if that fails.
        private fun openTar(archive: Path, compressor: String?, memoryLimitKiB: Int): ArchiveEntrySource {
            val file = archive.inputStream().buffered()
            try {
                val decompressed = openDecompressedInput(file, compressor, memoryLimitKiB)
                return TarEntrySource(TarArchiveInputStream(decompressed))
            } catch (error: IOException) {
                file.close()
                throw error
            }
        }

        private fun openDecompressedInput(input: InputStream, compressor: String?, memoryLimitKiB: Int): InputStream {
            return when (compressor) {
                null -> input
                else -> CompressorStreamFactory(false, memoryLimitKiB).createCompressorInputStream(compressor, input)
            }
        }
    }
}
