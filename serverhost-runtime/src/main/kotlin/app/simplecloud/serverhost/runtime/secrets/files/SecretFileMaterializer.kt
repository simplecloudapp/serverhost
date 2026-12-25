package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Writes the values of placeholders into the secret-managed files of a server directory and keeps its manifest. It
 * does the reading and writing; [SecretFileMaterializationPlanner] decides what each file becomes.
 */
internal class SecretFileMaterializer(
    private val accessCoordinator: SecretFileAccessCoordinator,
    private val fileWriter: SecretFileWriter = AtomicSecretFileWriter(),
) {

    /**
     * Resolves the placeholders in the files of [serverDirectory] that the manifest lists, that [copiedCandidates]
     * and [configuredBindings] name, and that [placeholderScan] finds.
     */
    fun materialize(
        serverDirectory: Path,
        values: SecretExpressionValues,
        copiedCandidates: Collection<Path> = emptyList(),
        configuredBindings: Collection<PendingSecretValueBinding> = emptyList(),
        placeholderScan: PlaceholderScan = PlaceholderScan.WITHOUT_MANIFEST,
    ): SecretMaterializationResult {
        val normalizedServerDirectory = serverDirectory.toAbsolutePath().normalize()
        if (!Files.isDirectory(normalizedServerDirectory, LinkOption.NOFOLLOW_LINKS)) {
            return SecretMaterializationResult(serverDirectoryFound = false)
        }

        return accessCoordinator.write(normalizedServerDirectory) {
            materializeLocked(
                normalizedServerDirectory.toRealPath(),
                values,
                copiedCandidates,
                configuredBindings,
                placeholderScan,
            )
        }
    }

    private fun materializeLocked(
        serverDirectory: Path,
        values: SecretExpressionValues,
        copiedCandidates: Collection<Path>,
        configuredBindings: Collection<PendingSecretValueBinding>,
        placeholderScan: PlaceholderScan,
    ): SecretMaterializationResult {
        val manifestExists = SecretFileManifestStore.exists(serverDirectory)
        val manifest = SecretFileManifestStore.load(serverDirectory)
        val candidatePaths = SecretFileLocator.resolveCandidates(serverDirectory, copiedCandidates)
        val configuredBindingsByFile = SecretFileLocator.resolveBindings(serverDirectory, configuredBindings)
        val scanRequired = isScanRequired(placeholderScan, manifestExists, manifest.discoveryRequired)
        val discovery = discoverIfRequired(serverDirectory, scanRequired)

        val namedPaths = manifest.files.keys + manifest.recordsBeforeWrite.keys + candidatePaths +
            configuredBindingsByFile.keys + discovery.paths
        val existingPaths = namedPaths.filter { relativePath -> existsInServerDirectory(serverDirectory, relativePath) }
        val snapshots = existingPaths.map { relativePath -> readSnapshot(serverDirectory, relativePath, manifest) }
        val plans = snapshots.map { snapshot -> planFile(snapshot, configuredBindingsByFile, values) }

        val records = plans
            .filter { plan -> plan.record.hasBindingMetadata() || plan.retainWhenUnresolved }
            .associate { plan -> plan.relativePath to plan.record }
        val discoveryRequired = !discovery.complete
        saveManifestBeforeWrite(serverDirectory, plans, records, discoveryRequired)

        val writeResults = plans.map(fileWriter::write)
        val filesWritten = writeResults.count { written -> written }
        SecretFileManifestStore.save(
            serverDirectory,
            SecretFileManifest(records, discoveryRequired = discoveryRequired),
        )

        return SecretMaterializationResult(
            serverDirectoryFound = true,
            managedFiles = records.size,
            filesDiscovered = discovery.paths.size,
            filesWritten = filesWritten,
            filesUnchanged = writeResults.size - filesWritten,
            substitutions = plans.sumOf(SecretMaterializationPlan::substitutions),
        )
    }

    private fun isScanRequired(
        placeholderScan: PlaceholderScan,
        manifestExists: Boolean,
        manifestAsksForScan: Boolean,
    ): Boolean = when (placeholderScan) {
        PlaceholderScan.ALWAYS -> true
        PlaceholderScan.WITHOUT_MANIFEST -> !manifestExists || manifestAsksForScan
        PlaceholderScan.WHEN_MANIFEST_ASKS -> manifestAsksForScan
    }

    private fun discoverIfRequired(serverDirectory: Path, scanRequired: Boolean): SecretFileDiscoveryResult =
        when {
            scanRequired -> SecretFileLocator.discover(serverDirectory)
            else -> SecretFileDiscoveryResult(emptySet(), complete = true)
        }

    private fun existsInServerDirectory(serverDirectory: Path, relativePath: Path): Boolean =
        Files.exists(serverDirectory.resolve(relativePath), LinkOption.NOFOLLOW_LINKS)

    private fun readSnapshot(
        serverDirectory: Path,
        relativePath: Path,
        manifest: SecretFileManifest,
    ): SecretFileSnapshot {
        val file = serverDirectory.resolve(relativePath).normalize()
        require(file.startsWith(serverDirectory)) { "Secret-managed file escapes the server directory: $relativePath" }
        SecretFilePathPolicy.requireSafeExisting(serverDirectory, file)
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            "Secret-managed path is not a regular file: $relativePath"
        }
        val content = Files.readString(file, StandardCharsets.UTF_8)
        require('\u0000' !in content) {
            "Secret-managed file is not a supported UTF-8 text file: $relativePath"
        }
        return SecretFileSnapshot(
            serverDirectory = serverDirectory,
            relativePath = relativePath,
            file = file,
            content = content,
            manifestRecord = manifest.files[relativePath],
            records = manifest.recordsOf(relativePath),
        )
    }

    private fun planFile(
        snapshot: SecretFileSnapshot,
        configuredBindingsByFile: Map<Path, List<SecretValueBinding>>,
        values: SecretExpressionValues,
    ): SecretMaterializationPlan {
        val configuredBindings = configuredBindingsByFile[snapshot.relativePath].orEmpty()
        return SecretFileMaterializationPlanner.plan(snapshot, configuredBindings, values)
    }

    // Saves the new records before any file changes, with the records of the files' current content, so that the
    // manifest describes every file whether or not the write gets to it.
    private fun saveManifestBeforeWrite(
        serverDirectory: Path,
        plans: List<SecretMaterializationPlan>,
        records: Map<Path, SecretFileRecord>,
        discoveryRequired: Boolean,
    ) {
        val changingPlans = plans.filter { plan -> plan.currentContent != plan.materializedContent }
        if (changingPlans.isEmpty()) return

        val recordsBeforeWrite = changingPlans.mapNotNull { plan -> recordBeforeWriteEntry(plan) }.toMap()
        val manifest = SecretFileManifest(records, recordsBeforeWrite, discoveryRequired)
        SecretFileManifestStore.save(serverDirectory, manifest)
    }

    private fun recordBeforeWriteEntry(plan: SecretMaterializationPlan): Pair<Path, SecretFileRecord>? {
        val recordBeforeWrite = plan.recordBeforeWrite ?: return null
        return plan.relativePath to recordBeforeWrite
    }
}
