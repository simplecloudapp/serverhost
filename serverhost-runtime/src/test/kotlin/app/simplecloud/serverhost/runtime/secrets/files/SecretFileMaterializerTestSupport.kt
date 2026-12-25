package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.file.Path

/** Materializes with the secrets and environment variables given as maps, as most tests do. */
internal fun SecretFileMaterializer.materialize(
    serverDirectory: Path,
    secrets: Map<String, String>,
    copiedCandidates: Collection<Path> = emptyList(),
    configuredBindings: Collection<PendingSecretValueBinding> = emptyList(),
    placeholderScan: PlaceholderScan = PlaceholderScan.WITHOUT_MANIFEST,
    environmentVariables: Map<String, String> = emptyMap(),
): SecretMaterializationResult = materialize(
    serverDirectory = serverDirectory,
    values = SecretExpressionValues(secrets, environmentVariables),
    copiedCandidates = copiedCandidates,
    configuredBindings = configuredBindings,
    placeholderScan = placeholderScan,
)
