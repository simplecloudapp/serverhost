package app.simplecloud.serverhost.shared.archive

import org.apache.commons.compress.MemoryLimitException
import org.apache.commons.compress.archivers.ArchiveException
import org.apache.commons.compress.archivers.ArchiveStreamFactory
import org.apache.commons.compress.compressors.CompressorException
import org.apache.commons.compress.compressors.CompressorStreamFactory
import org.apache.logging.log4j.LogManager
import java.io.BufferedInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

/**
 * The archive formats the workflow actions and the file browser write and read. Compressing knows the format by the
 * end of the archive's file name, extracting by the archive's content ([detectForExtraction]). It exists so that both
 * name a format one way: a [container] and, for tar, the [compressor] around it.
 *
 * @property compressor The [CompressorStreamFactory] name of the compression around a tar archive, or null
 */
enum class ArchiveType(
    val fileExtension: String,
    val container: Container,
    val compressor: String? = null,
) {
    TAR_GZ(".tar.gz", Container.TAR, CompressorStreamFactory.GZIP),
    TGZ(".tgz", Container.TAR, CompressorStreamFactory.GZIP),
    TAR_BZ2(".tar.bz2", Container.TAR, CompressorStreamFactory.BZIP2),
    TBZ2(".tbz2", Container.TAR, CompressorStreamFactory.BZIP2),
    TAR_XZ(".tar.xz", Container.TAR, CompressorStreamFactory.XZ),
    TXZ(".txz", Container.TAR, CompressorStreamFactory.XZ),
    ZIP(".zip", Container.ZIP),
    TAR(".tar", Container.TAR),
    SEVEN_Z(".7z", Container.SEVEN_Z),
    ;

    /** The archive format inside any compression; each is read and written by its own commons-compress classes. */
    enum class Container {
        ZIP,
        TAR,
        SEVEN_Z,
    }

    /** Whether this type and [other] are the same format, as `.tgz` and `.tar.gz` are. */
    fun isSameFormat(other: ArchiveType): Boolean = container == other.container && compressor == other.compressor

    companion object {
        /** The [CompressorStreamFactory] memory limit that means none. */
        const val NO_MEMORY_LIMIT = -1

        // The compressions around a tar archive that decompress reads, by their CompressorStreamFactory name.
        private val COMPRESSED_TAR_TYPES = mapOf(
            CompressorStreamFactory.GZIP to TAR_GZ,
            CompressorStreamFactory.BZIP2 to TAR_BZ2,
            CompressorStreamFactory.XZ to TAR_XZ,
        )

        /** The type whose extension the file name [archive] ends with, ignoring case, or null if none does. */
        fun fromFileName(archive: Path): ArchiveType? {
            val fileName = archive.fileName?.toString().orEmpty().lowercase()
            return entries.firstOrNull { type -> fileName.endsWith(type.fileExtension) }
        }

        private val logger = LogManager.getLogger(ArchiveType::class.java)

        /**
         * The type to extract [archive] as: the type of its content, or null if that is none of them (a zip, 7z or
         * tar archive, or a tar archive compressed with gzip, bzip2 or xz). A name that says another format, or none,
         * gets a warning; the content wins.
         *
         * @param memoryLimitKiB the most memory decompressing the start of a compressed tar archive may use, or
         *   [NO_MEMORY_LIMIT]
         * @throws ArchiveException caused by a [MemoryLimitException] if decompressing it needs more
         */
        fun detectForExtraction(archive: Path, memoryLimitKiB: Int): ArchiveType? {
            val contentType = fromContent(archive, memoryLimitKiB) ?: return null
            val nameType = fromFileName(archive)
            val nameSaysOtherFormat = nameType == null || !nameType.isSameFormat(contentType)
            if (nameSaysOtherFormat) {
                logger.warn(
                    "The content of '{}' is a {} archive, not what its name says; extracting it as one",
                    archive,
                    contentType.name,
                )
            }
            return contentType
        }

        /**
         * The type the content of [archive] has, whatever its name says, or null if it is none of them: a zip, 7z or
         * tar archive, or a tar archive compressed with gzip, bzip2 or xz.
         *
         * @param memoryLimitKiB the most memory decompressing the start of a compressed tar archive may use, or
         *   [NO_MEMORY_LIMIT]
         * @throws ArchiveException caused by a [MemoryLimitException] if decompressing it needs more
         */
        private fun fromContent(archive: Path, memoryLimitKiB: Int): ArchiveType? {
            return BufferedInputStream(Files.newInputStream(archive)).use { input ->
                findArchiveType(input) ?: findCompressedTarType(input, memoryLimitKiB)
            }
        }

        // The format of an uncompressed archive at the start of [input]; leaves [input] where it was.
        private fun findArchiveType(input: BufferedInputStream): ArchiveType? {
            val archiverName = detectArchiver(input)
            return when (archiverName) {
                ArchiveStreamFactory.ZIP, ArchiveStreamFactory.JAR -> ZIP
                ArchiveStreamFactory.SEVEN_Z -> SEVEN_Z
                ArchiveStreamFactory.TAR -> TAR
                else -> null
            }
        }

        // An xz header can ask for a dictionary of more than a GiB, which the decoder allocates when reading starts,
        // so [memoryLimitKiB] applies here too.
        private fun findCompressedTarType(input: BufferedInputStream, memoryLimitKiB: Int): ArchiveType? {
            val compressorName = detectCompressor(input) ?: return null
            val compressedTarType = COMPRESSED_TAR_TYPES[compressorName] ?: return null
            val decompressed = openDecompressed(compressorName, input, memoryLimitKiB) ?: return null
            val archiverName = detectArchiver(BufferedInputStream(decompressed))
            return when (archiverName) {
                ArchiveStreamFactory.TAR -> compressedTarType
                else -> null
            }
        }

        // The ArchiveStreamFactory name of what starts [input], or null if it is no archive commons-compress knows.
        // Decompressing [input] beyond its memory limit fails with an ArchiveException caused by a
        // MemoryLimitException.
        private fun detectArchiver(input: BufferedInputStream): String? {
            return try {
                ArchiveStreamFactory.detect(input)
            } catch (exception: ArchiveException) {
                val exceededMemoryLimit = exception.cause is MemoryLimitException
                when {
                    exceededMemoryLimit -> throw exception
                    else -> null
                }
            }
        }

        // [input] decompressed with [compressorName], or null if its header is broken: content can start with a
        // compression's signature and still be none, such as a text file that starts with "BZh". A header that needs
        // more than [memoryLimitKiB] fails as in [detectArchiver].
        private fun openDecompressed(
            compressorName: String,
            input: BufferedInputStream,
            memoryLimitKiB: Int,
        ): InputStream? {
            val compressorFactory = CompressorStreamFactory(false, memoryLimitKiB)
            return try {
                compressorFactory.createCompressorInputStream(compressorName, input)
            } catch (exception: CompressorException) {
                val memoryLimit = exception.cause as? MemoryLimitException ?: return null
                throw ArchiveException("Decompressing the archive needs too much memory", memoryLimit)
            }
        }

        // The CompressorStreamFactory name of what starts [input], or null if it is no compression it knows.
        private fun detectCompressor(input: BufferedInputStream): String? {
            return try {
                CompressorStreamFactory.detect(input)
            } catch (_: CompressorException) {
                null
            }
        }
    }
}
