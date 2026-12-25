package app.simplecloud.serverhost.workflows.util

import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import java.nio.file.Path

/**
 * The index of the files a server start's copy steps wrote with a secret placeholder in them, kept in the workflow
 * store, so that the runtime's `simplecloud/apply-secrets` step can skip searching the server directory. It exists so
 * that the store keys and the changes the copy and decompress actions and the runtime make have one home. Every
 * operation goes through [WorkflowContext.withWorkflowStore], because async steps share the store.
 */
object SecretCopyIndex {

    private const val ACTIVE_PATH = "secrets.copy-index-active"
    private const val CANDIDATES_PATH = "secrets.copy-index-candidates"
    private const val INCOMPLETE_PATH = "secrets.copy-index-incomplete"

    /**
     * Records that a copy looked for placeholders in the files it wrote, and that [copiedWithPlaceholders] (normalized
     * destination paths) have one.
     */
    fun recordCopied(context: WorkflowContext, copiedWithPlaceholders: List<Path>) {
        val copiedPaths = copiedWithPlaceholders.map { path -> path.toString() }
        context.withWorkflowStore { store ->
            ConfigurationPaths.nodeAt(store, ACTIVE_PATH).set(true)
            val candidatesNode = ConfigurationPaths.nodeAt(store, CANDIDATES_PATH)
            val recordedPaths = candidatesNode.getList(String::class.java).orEmpty()
            val indexedPaths = (recordedPaths + copiedPaths).distinct().sorted()
            candidatesNode.setList(String::class.java, indexedPaths)
        }
    }

    /**
     * Records that a step wrote files without looking for placeholders in them, so the index is incomplete and the
     * apply step must search the server directory.
     */
    fun markIncomplete(context: WorkflowContext) {
        context.withWorkflowStore { store ->
            ConfigurationPaths.nodeAt(store, INCOMPLETE_PATH).set(true)
        }
    }

    /** The index as recorded so far. */
    fun read(context: WorkflowContext): Recorded {
        return context.withWorkflowStore { store ->
            val candidatesNode = ConfigurationPaths.nodeAt(store, CANDIDATES_PATH)
            Recorded(
                active = ConfigurationPaths.nodeAt(store, ACTIVE_PATH).boolean,
                incomplete = ConfigurationPaths.nodeAt(store, INCOMPLETE_PATH).boolean,
                candidatePaths = candidatesNode.getList(String::class.java).orEmpty(),
            )
        }
    }

    /** Removes the index, once the apply step has used it. */
    fun clear(context: WorkflowContext) {
        context.withWorkflowStore { store ->
            ConfigurationPaths.nodeAt(store, ACTIVE_PATH).set(null)
            ConfigurationPaths.nodeAt(store, CANDIDATES_PATH).set(null)
            ConfigurationPaths.nodeAt(store, INCOMPLETE_PATH).set(null)
        }
    }

    /**
     * The index as [read] found it.
     * @property active Whether a copy looked for placeholders in the files it wrote
     * @property incomplete Whether a step wrote files without looking for placeholders in them
     * @property candidatePaths The normalized destination paths that have a placeholder
     */
    data class Recorded(val active: Boolean, val incomplete: Boolean, val candidatePaths: List<String>)
}
