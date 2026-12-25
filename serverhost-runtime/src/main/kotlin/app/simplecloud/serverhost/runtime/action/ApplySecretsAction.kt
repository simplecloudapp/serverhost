package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.runtime.secrets.files.PendingSecretBindings
import app.simplecloud.serverhost.runtime.secrets.files.PlaceholderScan
import app.simplecloud.serverhost.runtime.secrets.files.SecretExpressionValues
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileMaterializer
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import app.simplecloud.serverhost.workflows.util.SecretCopyIndex
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** Applies secret and environment values to the placeholders in a server's secret-managed files. */
class ApplySecretsAction(
    accessCoordinator: SecretFileAccessCoordinator,
) : WorkflowAction {

    private val materializer = SecretFileMaterializer(accessCoordinator)
    private val logger = LogManager.getLogger(ApplySecretsAction::class.java)

    override fun getIdentifier(): String = IDENTIFIER

    @Suppress("TooGenericExceptionCaught") // whatever fails, the step fails with its message
    override fun execute(
        stepConfig: WorkflowStepConfig,
        parameters: ConfigurationNode,
        context: WorkflowContext,
    ): ExecutionResult {
        return try {
            val directory = parameters.node("dir").string
                ?: return ExecutionResult.failure("Missing required parameter: dir")
            val contextNode = context.getContextNode()
            val translatedDirectory = ConfigurationUtils.translateString(directory, contextNode)
            val values = SecretExpressionValues.fromContext(contextNode)
            val copyIndex = SecretCopyIndex.read(context)
            val copyCandidates = copyIndex.candidatePaths.map { path -> parseCopyCandidate(path) }
            val configuredBindings = PendingSecretBindings.load(context)
            val persistentServer = contextNode.node("runtime", "persistent").getBoolean(false)

            val placeholderScan = when {
                copyIndex.incomplete -> PlaceholderScan.ALWAYS
                persistentServer || !copyIndex.active -> PlaceholderScan.WITHOUT_MANIFEST
                else -> PlaceholderScan.WHEN_MANIFEST_ASKS
            }

            val result = materializer.materialize(
                serverDirectory = Path.of(translatedDirectory),
                values = values,
                copiedCandidates = copyCandidates,
                configuredBindings = configuredBindings,
                placeholderScan = placeholderScan,
            )
            PendingSecretBindings.clear(context)
            SecretCopyIndex.clear(context)
            when {
                !result.serverDirectoryFound -> logger.debug(
                    "Server directory {} does not exist; skipping secret application",
                    translatedDirectory,
                )

                else -> logger.info(
                    "The secret manifest of {} lists {} files " +
                        "({} discovered, {} updated, {} unchanged, {} substitutions)",
                    translatedDirectory,
                    result.managedFiles,
                    result.filesDiscovered,
                    result.filesWritten,
                    result.filesUnchanged,
                    result.substitutions,
                )
            }
            ExecutionResult.success()
        } catch (error: Exception) {
            logger.error("Failed to apply secrets to managed files", error)
            ExecutionResult.failure(error.message ?: "Failed to apply secrets to managed files")
        }
    }

    private fun parseCopyCandidate(path: String): Path {
        try {
            return Path.of(path)
        } catch (error: InvalidPathException) {
            throw IllegalArgumentException("Secret copy index contains an invalid path: $path", error)
        }
    }

    companion object {
        internal const val IDENTIFIER = "simplecloud/apply-secrets"
    }
}
