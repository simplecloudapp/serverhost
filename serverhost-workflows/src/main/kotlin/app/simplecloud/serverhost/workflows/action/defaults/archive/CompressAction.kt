package app.simplecloud.serverhost.workflows.action.defaults.archive

import app.simplecloud.serverhost.shared.archive.ArchiveType
import app.simplecloud.serverhost.shared.files.replaceAtomically
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.action.defaults.findFileInTheWay
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.StepParameters
import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveOutputStream
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.compressors.CompressorException
import org.apache.commons.compress.compressors.CompressorStreamFactory
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import kotlin.io.path.exists

/**
 * Compresses files or directories into an archive.
 *
 * Parameters:
 * - from: String - The source path to compress.
 * - to: String - The destination path for the archive; its extension picks the format (see [ArchiveType]).
 * - replace: Boolean = true - Whether to replace an existing archive file. The new archive replaces it only once it is
 *   complete. With false, whatever exists at `to` is kept, with a warning, and nothing is compressed; so is a file
 *   where a parent directory of `to` would go.
 */
class CompressAction : WorkflowAction {
    private val logger = LogManager.getLogger(CompressAction::class.java)

    override fun getIdentifier(): String = "simplecloud/compress"

    override fun execute(
        stepConfig: WorkflowStepConfig,
        parameters: ConfigurationNode,
        context: WorkflowContext,
    ): ExecutionResult {
        val stepParameters = StepParameters(parameters, context.getContextNode())
        val translatedFrom = stepParameters.string("from")
            ?: return ExecutionResult.failure("Missing required parameter: from")
        val translatedTo = stepParameters.string("to")
            ?: return ExecutionResult.failure("Missing required parameter: to")
        val replace = stepParameters.boolean("replace", true)

        return try {
            compress(Paths.get(translatedFrom), Paths.get(translatedTo), replace)
        } catch (e: CompressorException) {
            logger.error("Compression error: ${e.message}", e)
            ExecutionResult.failure("Compression error: ${e.message}")
        } catch (e: IOException) {
            logger.error("IO error during compression: ${e.message}", e)
            ExecutionResult.failure("IO error during compression: ${e.message}")
        } catch (e: IllegalArgumentException) {
            logger.error("Parameter error: ${e.message}", e)
            ExecutionResult.failure("Parameter error: ${e.message}")
        }
    }

    private fun compress(from: Path, to: Path, replace: Boolean): ExecutionResult {
        if (!from.exists()) {
            return ExecutionResult.failure("Path does not exist: $from")
        }

        val archiveType = ArchiveType.fromFileName(to)
            ?: return ExecutionResult.failure("Unsupported archive format: ${to.fileName}")

        logger.info("Compressing '$from' to '$to' (format=${archiveType.name}, replace=$replace)")

        val keptPath = when {
            replace -> null
            to.exists() -> to
            else -> findFileInTheWay(to.toAbsolutePath())
        }
        if (keptPath != null) {
            logger.warn("Kept what already exists at {}; {} wasn't compressed to {}", keptPath, from, to)
            return ExecutionResult.success()
        }

        val entries = ArchiveSourceEntry.listFor(from)
        writeArchive(entries, to.toAbsolutePath(), archiveType)
        logger.info("Successfully created archive: $to")
        return ExecutionResult.success()
    }

    /**
     * Writes the archive to a temporary file next to [archive] and moves it over [archive] once it is complete, so a
     * failure keeps an existing archive. The temporary file is deleted if anything fails.
     */
    private fun writeArchive(entries: List<ArchiveSourceEntry>, archive: Path, archiveType: ArchiveType) {
        Files.createDirectories(archive.parent)
        // In the archive's directory, so that the move stays on one file system.
        val temporaryArchive = archive.resolveSibling("${archive.fileName}.${UUID.randomUUID()}.part")
        try {
            when (archiveType.container) {
                ArchiveType.Container.ZIP -> writeZip(entries, temporaryArchive)
                ArchiveType.Container.TAR -> writeTar(entries, temporaryArchive, archiveType.compressor)
                ArchiveType.Container.SEVEN_Z -> writeSevenZ(entries, temporaryArchive)
            }
            replaceAtomically(temporaryArchive, archive)
        } finally {
            Files.deleteIfExists(temporaryArchive)
        }
    }

    private fun writeZip(entries: List<ArchiveSourceEntry>, file: Path) {
        ZipArchiveOutputStream(file).use { zipOut -> writeEntries(entries, zipOut) }
    }

    private fun writeTar(entries: List<ArchiveSourceEntry>, file: Path, compressor: String?) {
        openTarOutput(file, compressor).use { tarOut -> writeEntries(entries, tarOut) }
    }

    /**
     * Opens a tar stream into [file], compressed with [compressor] if it isn't null. The tar stream closes the streams
     * below it; if opening fails, the file stream is closed here.
     */
    private fun openTarOutput(file: Path, compressor: String?): TarArchiveOutputStream {
        val fileOut = Files.newOutputStream(file)
        try {
            val compressedOut: OutputStream = when (compressor) {
                null -> fileOut
                else -> CompressorStreamFactory().createCompressorOutputStream(compressor, fileOut)
            }
            val tarOut = TarArchiveOutputStream(compressedOut)
            // POSIX (pax) headers, so that paths longer than 100 bytes and files over 8 GiB can be stored.
            tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            tarOut.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            return tarOut
        } catch (e: CompressorException) {
            fileOut.close()
            throw e
        }
    }

    private fun <E : ArchiveEntry> writeEntries(entries: List<ArchiveSourceEntry>, archiveOut: ArchiveOutputStream<E>) {
        for (entry in entries) {
            val archiveEntry = archiveOut.createArchiveEntry(entry.path.toFile(), entry.name)
            archiveOut.putArchiveEntry(archiveEntry)
            if (!entry.isDirectory) {
                Files.newInputStream(entry.path).use { input -> input.copyTo(archiveOut) }
            }
            archiveOut.closeArchiveEntry()
        }
    }

    private fun writeSevenZ(entries: List<ArchiveSourceEntry>, file: Path) {
        SevenZOutputFile(file.toFile()).use { sevenZOut ->
            for (entry in entries) {
                val archiveEntry = sevenZOut.createArchiveEntry(entry.path.toFile(), entry.name)
                sevenZOut.putArchiveEntry(archiveEntry)
                if (!entry.isDirectory) {
                    Files.newInputStream(entry.path).use { input -> sevenZOut.write(input) }
                }
                sevenZOut.closeArchiveEntry()
            }
        }
    }
}
