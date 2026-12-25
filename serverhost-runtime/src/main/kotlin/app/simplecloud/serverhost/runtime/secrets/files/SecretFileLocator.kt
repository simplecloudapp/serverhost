package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.workflows.util.SecretPlaceholderDetector
import org.apache.logging.log4j.LogManager
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Finds the files of a server directory that may hold placeholders, as safe paths relative to the directory. */
internal object SecretFileLocator {

    private val logger = LogManager.getLogger(SecretFileLocator::class.java)

    /** The [candidates] that are safe files in [serverDirectory]; the others are left out. */
    fun resolveCandidates(serverDirectory: Path, candidates: Collection<Path>): Set<Path> =
        candidates.mapNotNull { candidate -> resolveCandidate(serverDirectory, candidate) }.toSet()

    /** The [bindings] by the file they belong to. A binding of a file that isn't safe in [serverDirectory] fails. */
    fun resolveBindings(
        serverDirectory: Path,
        bindings: Collection<PendingSecretValueBinding>,
    ): Map<Path, List<SecretValueBinding>> =
        bindings.groupBy(
            keySelector = { pending -> requireSafeBindingFile(serverDirectory, pending.file) },
            valueTransform = PendingSecretValueBinding::binding,
        )

    /**
     * Scans [serverDirectory] for files with placeholders. The result is incomplete if a file that may hold one
     * couldn't be read.
     */
    fun discover(serverDirectory: Path): SecretFileDiscoveryResult {
        val inspections = buildList {
            val visitor = PlaceholderSearchVisitor(serverDirectory) { inspection -> add(inspection) }
            Files.walkFileTree(serverDirectory, visitor)
        }
        return SecretFileDiscoveryResult(
            paths = inspections.filterIsInstance<Inspection.Found>().map(Inspection.Found::path).toSet(),
            complete = Inspection.Failed !in inspections,
        )
    }

    /**
     * Passes the inspection of each file below [serverDirectory] that may hold a placeholder to [recordInspection],
     * and [Inspection.Failed] for such a file it can't visit. It skips the serverhost's internal directories.
     */
    private class PlaceholderSearchVisitor(
        private val serverDirectory: Path,
        private val recordInspection: (Inspection) -> Unit,
    ) : SimpleFileVisitor<Path>() {

        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            val internalDirectory = dir != serverDirectory &&
                SecretFilePathPolicy.isInternal(serverDirectory.relativize(dir))
            return when {
                internalDirectory -> FileVisitResult.SKIP_SUBTREE
                else -> FileVisitResult.CONTINUE
            }
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val worthInspecting = attrs.isRegularFile &&
                SecretPlaceholderDetector.shouldInspect(file, attrs.size())
            if (worthInspecting) {
                recordInspection(inspect(serverDirectory, file, attrs.size()))
            }
            return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
            if (SecretPlaceholderDetector.isPotentialTextFile(file)) {
                recordInspection(Inspection.Failed)
                logger.warn("Could not visit {} while looking for secret placeholders: {}", file, exc.message)
            }
            return FileVisitResult.CONTINUE
        }
    }

    private fun inspect(serverDirectory: Path, file: Path, size: Long): Inspection {
        return try {
            val containsPlaceholder = SecretPlaceholderDetector.contains(file, size)
            when {
                containsPlaceholder -> Inspection.Found(serverDirectory.relativize(file))
                else -> Inspection.NoPlaceholder
            }
        } catch (error: IOException) {
            logger.warn("Could not inspect {} while looking for secret placeholders: {}", file, error.message)
            Inspection.Failed
        }
    }

    private fun requireSafeBindingFile(serverDirectory: Path, file: Path): Path =
        requireNotNull(resolveCandidate(serverDirectory, file)) {
            "Configured secret binding is outside the server directory or uses an unsafe path: $file"
        }

    private fun resolveCandidate(serverDirectory: Path, candidate: Path): Path? {
        if (Files.isSymbolicLink(candidate)) return null
        val normalizedCandidate = when {
            Files.exists(candidate, LinkOption.NOFOLLOW_LINKS) -> candidate.toRealPath()
            else -> candidate.toAbsolutePath().normalize()
        }
        if (!normalizedCandidate.startsWith(serverDirectory) || normalizedCandidate == serverDirectory) return null
        val relativePath = serverDirectory.relativize(normalizedCandidate)
        if (SecretFilePathPolicy.isInternal(relativePath)) return null
        return SecretFilePathPolicy.validateRelative(relativePath.toString())
    }

    private sealed interface Inspection {
        data class Found(val path: Path) : Inspection

        data object NoPlaceholder : Inspection

        data object Failed : Inspection
    }
}
