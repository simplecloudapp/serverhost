package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.StepParameters
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Deletes files or directories.
 *
 * Parameters:
 * - path: String - The path to the file or directory to delete.
 * - force: Boolean = true - Whether to force deletion (can delete non-empty directories).
 * - min-age: String (optional) - Only delete files/directories older than this duration, given as a number and a unit:
 *   `d` (days), `h` (hours), `m` (minutes) or `s` (seconds), for example `7d`. With force, a directory that still holds
 *   younger files is kept.
 */
class DeleteAction : WorkflowAction {
    private val logger = LogManager.getLogger(DeleteAction::class.java)

    override fun getIdentifier(): String = "simplecloud/delete"

    override fun execute(
        stepConfig: WorkflowStepConfig,
        parameters: ConfigurationNode,
        context: WorkflowContext,
    ): ExecutionResult {
        val stepParameters = StepParameters(parameters, context.getContextNode())
        val translatedPath = stepParameters.string("path")
            ?: return ExecutionResult.failure("Missing required parameter: path")
        val force = stepParameters.boolean("force", true)
        val minAgeParam = stepParameters.string("min-age")

        logger.info("Deleting path '$translatedPath' (force=$force, min-age=${minAgeParam ?: "none"})")

        return try {
            val minAge = parseMinAge(minAgeParam)
            delete(Paths.get(translatedPath), force, minAge)
        } catch (e: IOException) {
            failWith(e)
        } catch (e: UncheckedIOException) {
            failWith(e)
        } catch (e: IllegalArgumentException) {
            failWith(e)
        }
    }

    private fun failWith(error: Exception): ExecutionResult {
        logger.error("Error during delete operation", error)
        return ExecutionResult.failure("Error during delete operation: ${error.message}")
    }

    private fun delete(path: Path, force: Boolean, minAge: Duration?): ExecutionResult = when {
        !path.exists() -> skipMissingPath(path)
        !path.isDirectory() -> deleteFile(path, minAge)
        force -> deleteTree(path, minAge)
        else -> deleteEmptyDirectory(path, minAge)
    }

    private fun skipMissingPath(path: Path): ExecutionResult {
        logger.info("Path does not exist, nothing to delete: $path")
        return ExecutionResult.success()
    }

    private fun deleteFile(file: Path, minAge: Duration?): ExecutionResult {
        deleteEntryIfOld(file, minAge)
        logger.info("Deletion completed for path: $file")
        return ExecutionResult.success()
    }

    /**
     * Deletes what is below the directory before the directory itself. With [minAge], a directory that still holds
     * something, which was kept for being younger, is kept too.
     */
    private fun deleteTree(directory: Path, minAge: Duration?): ExecutionResult {
        val paths = Files.walk(directory).use { walk -> walk.sorted(Comparator.reverseOrder()).toList() }
        for (path in paths) {
            when {
                minAge != null && isNonEmptyDirectory(path) -> logger.info("Keeping $path: it holds younger files")
                else -> deleteEntryIfOld(path, minAge)
            }
        }
        logger.info("Deletion completed for path: $directory")
        return ExecutionResult.success()
    }

    private fun deleteEmptyDirectory(directory: Path, minAge: Duration?): ExecutionResult {
        return try {
            deleteEntryIfOld(directory, minAge)
            logger.info("Deletion completed for path: $directory")
            ExecutionResult.success()
        } catch (_: DirectoryNotEmptyException) {
            ExecutionResult.failure(
                "Error during delete operation: Cannot delete non-empty directory: $directory. " +
                    "Use force=true to delete non-empty directories.",
            )
        }
    }

    // Deletes [path] unless it is younger than [minAge]; a directory that is not empty fails to delete.
    private fun deleteEntryIfOld(path: Path, minAge: Duration?) {
        when {
            isOldEnough(path, minAge) -> Files.delete(path)
            else -> logger.info("Skipping deletion: $path")
        }
    }

    private fun isOldEnough(path: Path, minAge: Duration?): Boolean {
        if (minAge == null) {
            return true
        }
        val lastModified = Files.getLastModifiedTime(path).toMillis()
        val ageMillis = System.currentTimeMillis() - lastModified
        return ageMillis >= minAge.toMillis()
    }

    private fun isNonEmptyDirectory(path: Path): Boolean {
        return path.isDirectory(LinkOption.NOFOLLOW_LINKS) &&
            Files.list(path).use { entries -> entries.findFirst().isPresent }
    }

    private companion object {
        val DURATION_PATTERN = Regex("(\\d+)([dhms])")

        // Null when [minAgeParam] is missing: then everything is deleted, whatever its age.
        private fun parseMinAge(minAgeParam: String?): Duration? {
            if (minAgeParam == null) {
                return null
            }
            val match = DURATION_PATTERN.matchEntire(minAgeParam.trim())
                ?: throw IllegalArgumentException("Invalid duration format: $minAgeParam")
            val value = match.groupValues[1].toLong()
            return when (match.groupValues[2]) {
                "d" -> Duration.ofDays(value)

                "h" -> Duration.ofHours(value)

                "m" -> Duration.ofMinutes(value)

                // "s", the only other unit the pattern allows
                else -> Duration.ofSeconds(value)
            }
        }
    }
}
