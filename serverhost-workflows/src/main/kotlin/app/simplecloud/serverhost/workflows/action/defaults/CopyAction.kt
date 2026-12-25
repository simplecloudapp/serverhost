package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.SecretCopyIndex
import app.simplecloud.serverhost.workflows.util.StepParameters
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Copies files or directories from one location to another.
 *
 * Parameters:
 * - from: String - The source path to copy from. If it doesn't exist, nothing is copied and the step succeeds, unless
 *   `init-dir-if-missing` is set: then it is created as an empty directory and copied.
 * - to: String - The destination path to copy to.
 * - replace: Boolean = true - Whether to replace existing files at the destination; with false, existing files are
 *   kept and only missing ones are copied. A file where a directory would go (also a parent directory of `to`), or a
 *   directory where a file would go, is kept too, with a warning, and what would replace it isn't copied.
 * - init-dir-if-missing: Boolean = false - Whether to create the source directory if it doesn't exist.
 * - exclude: String | List<String> (optional) - Paths or glob patterns to skip while copying.
 *   Glob patterns are matched against the path relative to the source root, other entries are paths
 *   (relative ones are resolved against the working directory). An excluded directory is skipped with
 *   everything below it.
 * - index-secret-placeholders: Boolean = true - Detect secret placeholders while copying and expose
 *   their destination paths to later workflow actions.
 */
class CopyAction : WorkflowAction {
    private val logger = LogManager.getLogger(CopyAction::class.java)

    override fun getIdentifier(): String = "simplecloud/copy"

    override fun execute(
        stepConfig: WorkflowStepConfig,
        parameters: ConfigurationNode,
        context: WorkflowContext,
    ): ExecutionResult {
        val stepParameters = StepParameters(parameters, context.getContextNode())
        val translatedFromPath = stepParameters.string("from")
            ?: return ExecutionResult.failure("Missing required parameter: from")
        val translatedToPath = stepParameters.string("to")
            ?: return ExecutionResult.failure("Missing required parameter: to")
        val initDirIfMissing = stepParameters.boolean("init-dir-if-missing", false)
        val options = CopyOptions(
            replace = stepParameters.boolean("replace", true),
            excludeRules = CopyExcludeRules.resolve(parameters.node("exclude"), context),
            indexSecretPlaceholders = stepParameters.boolean("index-secret-placeholders", true),
        )

        logger.info(
            "Copying from '$translatedFromPath' to '$translatedToPath' " +
                "(replace=${options.replace}, init-dir-if-missing=$initDirIfMissing, " +
                "excludes=${options.excludeRules.size})",
        )

        val from = Paths.get(translatedFromPath)
        val to = Paths.get(translatedToPath)

        return try {
            when {
                from.exists() -> copySource(from, to, options, context)
                initDirIfMissing -> createSourceAndCopy(from, to, options, context)
                else -> skipMissingSource(from)
            }
        } catch (e: IOException) {
            logger.error("Error during copy operation", e)
            ExecutionResult.failure("Error during copy operation: ${e.message}")
        }
    }

    // The default setup workflow copies directories that may be missing, such as the group's cache, so a missing
    // source is no failure.
    private fun skipMissingSource(from: Path): ExecutionResult {
        logger.info("Source '{}' is missing, nothing copied", from)
        return ExecutionResult.success()
    }

    private fun createSourceAndCopy(
        from: Path,
        to: Path,
        options: CopyOptions,
        context: WorkflowContext,
    ): ExecutionResult {
        logger.info("Source directory doesn't exist, creating it: $from")
        Files.createDirectories(from)
        return copySource(from, to, options, context)
    }

    // A directory is copied to [to] with everything below it.
    private fun copySource(from: Path, to: Path, options: CopyOptions, context: WorkflowContext): ExecutionResult {
        when {
            from.isDirectory() -> {
                val copiedWithPlaceholders = copyEntry(from, from, to, options)
                recordSecretCopyIndex(context, options, copiedWithPlaceholders)
            }

            options.excludeRules.isExcluded(from, from) ->
                logger.info("Skipping excluded source file '{}'", from)

            else -> {
                val copiedWithPlaceholders = listOfNotNull(copySourceFile(from, to, options))
                recordSecretCopyIndex(context, options, copiedWithPlaceholders)
            }
        }
        return ExecutionResult.success()
    }

    // A file copied to an existing directory goes into it, as `cp` does.
    private fun copySourceFile(from: Path, to: Path, options: CopyOptions): Path? {
        val target = when {
            to.isDirectory() -> to.resolve(from.fileName)
            else -> to
        }
        return FileCopy.copyCreatingParents(from, target, options.replace, options.indexSecretPlaceholders)
    }

    /**
     * Copies [path], which lies below [sourceRoot] (or is it), to the same place below [targetRoot]. Like
     * [Files.walkFileTree] without following links, a symbolic link is copied as a file (see [FileCopy.copy]), and the
     * source root, a directory, is never excluded.
     *
     * @return The copied destinations that contain secret expressions
     */
    private fun copyEntry(sourceRoot: Path, path: Path, targetRoot: Path, options: CopyOptions): List<Path> {
        val targetPath = targetRoot.resolve(sourceRoot.relativize(path))
        val excluded = path != sourceRoot && options.excludeRules.isExcluded(sourceRoot, path)
        return when {
            excluded -> {
                logger.info("Skipping excluded '{}'", path)
                emptyList()
            }

            path.isDirectory(LinkOption.NOFOLLOW_LINKS) -> copyDirectoryEntry(sourceRoot, path, targetRoot, options)

            else -> listOfNotNull(FileCopy.copy(path, targetPath, options.replace, options.indexSecretPlaceholders))
        }
    }

    // With replace=false, a file where the directory would go is kept, and nothing below the directory is copied.
    private fun copyDirectoryEntry(
        sourceRoot: Path,
        directory: Path,
        targetRoot: Path,
        options: CopyOptions,
    ): List<Path> {
        val targetPath = targetRoot.resolve(sourceRoot.relativize(directory))
        val fileInTheWay = when {
            options.replace -> null
            else -> findFileInTheWay(targetPath)
        }
        return when (fileInTheWay) {
            null -> copyDirectoryContent(sourceRoot, directory, targetRoot, options)
            else -> keepFileInTheWay(fileInTheWay, targetPath, directory)
        }
    }

    private fun copyDirectoryContent(
        sourceRoot: Path,
        directory: Path,
        targetRoot: Path,
        options: CopyOptions,
    ): List<Path> {
        val targetPath = targetRoot.resolve(sourceRoot.relativize(directory))
        val children = Files.list(directory).use { entries -> entries.toList() }
        if (!targetPath.exists()) {
            Files.createDirectories(targetPath)
        }
        return children.flatMap { child -> copyEntry(sourceRoot, child, targetRoot, options) }
    }

    private fun keepFileInTheWay(fileInTheWay: Path, targetPath: Path, directory: Path): List<Path> {
        logger.warn(
            "Kept the existing file {}; the directory {}/ from {} wasn't copied",
            fileInTheWay,
            targetPath,
            directory,
        )
        return emptyList()
    }

    private fun recordSecretCopyIndex(
        context: WorkflowContext,
        options: CopyOptions,
        copiedWithPlaceholders: List<Path>,
    ) {
        when {
            options.indexSecretPlaceholders -> SecretCopyIndex.recordCopied(context, copiedWithPlaceholders)

            // A later secret application step must search the server directory, because this copy may have written
            // placeholders that were intentionally not indexed.
            else -> SecretCopyIndex.markIncomplete(context)
        }
    }

    /**
     * How a copy treats existing files, exclusions and secret placeholders.
     */
    private data class CopyOptions(
        val replace: Boolean,
        val excludeRules: CopyExcludeRules,
        val indexSecretPlaceholders: Boolean,
    )
}
