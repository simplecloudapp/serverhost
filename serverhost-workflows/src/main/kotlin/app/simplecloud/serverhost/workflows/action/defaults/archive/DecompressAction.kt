package app.simplecloud.serverhost.workflows.action.defaults.archive

import app.simplecloud.serverhost.shared.archive.ArchiveType
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.action.defaults.findFileInTheWay
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.SecretCopyIndex
import app.simplecloud.serverhost.workflows.util.StepParameters
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.CompressorException
import org.apache.commons.compress.compressors.CompressorStreamFactory
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Extracts files from an archive to a destination directory.
 *
 * Parameters:
 * - from: String - The path to the archive file. Its content picks the format (see
 *   [ArchiveType.detectForExtraction]); a name that says another format only gets a warning.
 * - to: String - The destination directory to extract to.
 * - replace: Boolean = true - Whether to replace existing files; with false, existing files are kept. A file where a
 *   directory would go, or a directory where a file would go, is kept too, with a warning, and the entries that would
 *   replace it aren't extracted.
 *
 * An entry whose path leads outside the destination, through `..` or as an absolute path, fails the step.
 */
class DecompressAction : WorkflowAction {
    private val logger = LogManager.getLogger(DecompressAction::class.java)

    override fun getIdentifier(): String = "simplecloud/decompress"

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
            decompress(Paths.get(translatedFrom), Paths.get(translatedTo), replace, context)
        } catch (e: UnsafeArchiveEntryException) {
            logger.error("Unsafe archive: ${e.message}", e)
            ExecutionResult.failure(e.message ?: "Archive entry is outside of the target directory")
        } catch (e: CompressorException) {
            logger.error("Compression error: ${e.message}", e)
            ExecutionResult.failure("Compression error: ${e.message}")
        } catch (e: IOException) {
            logger.error("IO error during decompression: ${e.message}", e)
            ExecutionResult.failure("IO error during decompression: ${e.message}")
        } catch (e: IllegalArgumentException) {
            logger.error("Parameter error: ${e.message}", e)
            ExecutionResult.failure("Parameter error: ${e.message}")
        }
    }

    private fun decompress(from: Path, to: Path, replace: Boolean, context: WorkflowContext): ExecutionResult {
        // Normalized, so entry paths (normalized below) can be compared with it, also for `./out`.
        val targetDir = to.toAbsolutePath().normalize()

        if (!from.exists()) {
            return ExecutionResult.failure("Archive file does not exist: $from")
        }

        // Without a memory limit, like the extraction below.
        val archiveType = ArchiveType.detectForExtraction(from, ArchiveType.NO_MEMORY_LIMIT)
            ?: return ExecutionResult.failure("Unsupported archive format: ${from.fileName}")

        logger.info("Decompressing '$from' to '$to' (format=${archiveType.name}, replace=$replace)")

        val fileInTheWay = when {
            replace -> null
            else -> findFileInTheWay(targetDir)
        }
        if (fileInTheWay != null) {
            logger.warn("Kept the existing file {}; {} wasn't extracted to {}", fileInTheWay, from, targetDir)
            return ExecutionResult.success()
        }
        Files.createDirectories(targetDir)
        when (archiveType.container) {
            ArchiveType.Container.ZIP -> extractZip(from, targetDir, replace)
            ArchiveType.Container.TAR -> extractTar(from, targetDir, archiveType.compressor, replace)
            ArchiveType.Container.SEVEN_Z -> extractSevenZ(from, targetDir, replace)
        }
        // The extracted files were not searched for secret placeholders.
        SecretCopyIndex.markIncomplete(context)

        logger.info("Successfully extracted archive to: $targetDir")
        return ExecutionResult.success()
    }

    private fun extractZip(archiveFile: Path, targetDir: Path, replace: Boolean) {
        val fileIn = BufferedInputStream(Files.newInputStream(archiveFile))
        ZipArchiveInputStream(fileIn).use { zipIn -> extractEntries(zipIn, targetDir, replace) }
    }

    private fun extractTar(archiveFile: Path, targetDir: Path, compressor: String?, replace: Boolean) {
        openTarInput(archiveFile, compressor).use { tarIn -> extractEntries(tarIn, targetDir, replace) }
    }

    /**
     * Opens the tar stream of [archiveFile], decompressed with [compressor] if it isn't null. The tar stream closes
     * the streams below it; if opening fails, the file stream is closed here.
     */
    private fun openTarInput(archiveFile: Path, compressor: String?): TarArchiveInputStream {
        val fileIn = BufferedInputStream(Files.newInputStream(archiveFile))
        try {
            val decompressedIn: InputStream = when (compressor) {
                null -> fileIn
                else -> CompressorStreamFactory().createCompressorInputStream(compressor, fileIn)
            }
            return TarArchiveInputStream(decompressedIn)
        } catch (e: CompressorException) {
            fileIn.close()
            throw e
        }
    }

    private fun extractEntries(archiveIn: ArchiveInputStream<*>, targetDir: Path, replace: Boolean) {
        while (true) {
            val entry = archiveIn.nextEntry ?: break
            extractEntry(entry.name, entry.isDirectory, targetDir, replace, archiveIn)
        }
    }

    private fun extractSevenZ(archiveFile: Path, targetDir: Path, replace: Boolean) {
        val sevenZBuilder = SevenZFile.builder().setFile(archiveFile.toFile())
        sevenZBuilder.get().use { sevenZFile ->
            val currentEntryData = currentEntryData(sevenZFile)
            while (true) {
                val entry = sevenZFile.nextEntry ?: break
                extractEntry(entry.name, entry.isDirectory, targetDir, replace, currentEntryData)
            }
        }
    }

    /**
     * The data of the current entry of [sevenZFile] as a stream, read with [SevenZFile.read] like the entries of an
     * [ArchiveInputStream]. [SevenZFile.getInputStream] is not used: it switches to random access, which can make
     * the next entry of a solid archive start over at the beginning of its block.
     */
    private fun currentEntryData(sevenZFile: SevenZFile): InputStream = object : InputStream() {
        override fun read(): Int = sevenZFile.read()

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = sevenZFile.read(buffer, offset, length)
    }

    /**
     * Extracts the current entry of an archive below [targetDir], which is absolute and normalized. The entry name is
     * used as it is, `..` within a name like `config..yml` included; only a path that leads outside [targetDir] is
     * rejected.
     * @param data The entry's data; it is not closed
     */
    private fun extractEntry(
        name: String,
        isDirectory: Boolean,
        targetDir: Path,
        replace: Boolean,
        data: InputStream,
    ) {
        val targetPath = targetDir.resolve(name).normalize()

        if (!targetPath.startsWith(targetDir)) {
            throw UnsafeArchiveEntryException("Archive entry is outside of the target directory: $name")
        }

        // The directory the entry is, or the one it is in.
        val entryDirectory = when {
            isDirectory -> targetPath
            else -> targetPath.parent
        }
        val fileInTheWay = when {
            replace -> null
            else -> findFileInTheWay(entryDirectory)
        }
        when {
            fileInTheWay != null -> logger.warn(
                "Kept the existing file {}; the entry {} wasn't extracted",
                fileInTheWay,
                name,
            )

            isDirectory -> Files.createDirectories(targetPath)

            else -> extractFile(targetPath, replace, data)
        }
    }

    private fun extractFile(targetPath: Path, replace: Boolean, data: InputStream) {
        Files.createDirectories(targetPath.parent)
        when {
            replace -> Files.copy(data, targetPath, StandardCopyOption.REPLACE_EXISTING)

            targetPath.isDirectory() -> logger.warn(
                "Kept the existing directory {}/; a file entry wasn't extracted",
                targetPath,
            )

            !targetPath.exists() -> Files.copy(data, targetPath)

            else -> logger.debug("Keeping existing '{}' (replace=false)", targetPath)
        }
    }
}
