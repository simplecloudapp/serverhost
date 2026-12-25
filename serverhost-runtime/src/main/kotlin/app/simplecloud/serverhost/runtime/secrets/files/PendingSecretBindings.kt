package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.ConfigurationPaths
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Path

/**
 * The secret bindings a configurator step wrote into server files, kept in the workflow store until the
 * `simplecloud/apply-secrets` step of the same server start reads them.
 */
internal object PendingSecretBindings {
    private const val STORE_PATH = "secrets.configurator-bindings"

    fun add(context: WorkflowContext, bindings: Collection<PendingSecretValueBinding>) {
        if (bindings.isEmpty()) return
        context.withWorkflowStore { store ->
            val bindingsNode = ConfigurationPaths.nodeAt(store, STORE_PATH)
            for (pending in bindings) {
                val node = bindingsNode.appendListNode()
                val file = pending.file.toAbsolutePath().normalize()
                node.node("file").set(file.toString())
                SecretValueBindingNodes.write(node, pending.binding)
            }
        }
    }

    fun load(context: WorkflowContext): List<PendingSecretValueBinding> {
        return context.withWorkflowStore { store ->
            val nodes = ConfigurationPaths.nodeAt(store, STORE_PATH).childrenList()
            nodes.map { node -> readPendingBinding(node) }
        }
    }

    private fun readPendingBinding(node: ConfigurationNode): PendingSecretValueBinding {
        val file = requireNotNull(node.node("file").string) { "Pending secret binding is missing its file" }
        return PendingSecretValueBinding(Path.of(file), SecretValueBindingNodes.read(node))
    }

    fun clear(context: WorkflowContext) {
        context.withWorkflowStore { store ->
            ConfigurationPaths.nodeAt(store, STORE_PATH).set(null)
        }
    }
}
