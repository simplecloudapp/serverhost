package app.simplecloud.serverhost.workflows.executor

import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.util.ConfigurationPaths
import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Represents the context for a workflow execution.
 * Contains variables and other state needed during execution. Async steps share the context and may run at the same
 * time as other steps: the value store and the context sections are thread-safe, and the runtime configuration, which
 * holds the workflow store, is changed only through [withRuntimeConfig] and [withWorkflowStore], which hold a lock that
 * [getContextNode] holds too while it copies the runtime configuration. The variables are a plain configuration node
 * that is not synchronised, so steps running at the same time must not change them.
 *
 * @param workflowConfig The workflow; its variables are translated once, when the context is created
 */
class WorkflowContext(
    internal val workflowExecutor: WorkflowExecutor,
    workflowConfig: WorkflowConfig,
    private val runtimeConfig: ConfigurationNode = BasicConfigurationNode.root(),
    clock: Clock = Clock.systemDefaultZone(),
) {

    companion object {
        private const val WORKFLOW_STORE_ROOT_KEY = "workflow-store"
    }

    /** The results and jobs of this execution's async steps, kept by the [WorkflowExecutor]. */
    internal val executionRecord = ExecutionRecord()

    private val timeVariables: ConfigurationNode = TimeVariables.create(clock)

    /**
     * The resolved variables after translation.
     *
     * We translate the workflow variables using a context node that includes the variables themselves.
     * This allows for variable references within variable definitions, for example:
     *
     * variables:
     *   greeting: Hello
     *   target: World
     *   message: "{{ vars.greeting }} {{ vars.target }}"
     */
    private val resolvedVariables: ConfigurationNode = ConfigurationUtils.translateNode(
        workflowConfig.variables,
        createContextNode(runtimeConfig, workflowConfig.variables, timeVariables),
    )

    private val store = ConcurrentHashMap<String, StoredValue<*>>()
    private val contextSections = ConcurrentHashMap<String, ConfigurationNode>()

    // Held while the runtime configuration, which holds the workflow store, changes and while it is copied.
    private val runtimeConfigLock = ReentrantLock()

    /**
     * Sets the variable at the dot-separated [path] (see [ConfigurationPaths.nodeAt]), so that
     * templates read it as `{{ vars.<path> }}`: `upload.response.code` is read as
     * `{{ vars.upload.response.code }}`. Not synchronised; see the class documentation.
     * @param value The value to set
     */
    fun setVariable(path: String, value: String) {
        ConfigurationPaths.nodeAt(resolvedVariables, path).set(value)
    }

    /**
     * Runs [update] with the runtime configuration and returns its result, while holding the lock that
     * [getContextNode] holds while it copies the runtime configuration: an async step may copy it at the same time.
     * [update] must not keep the node, as using it later wouldn't hold the lock.
     */
    fun <T> withRuntimeConfig(update: (runtimeConfig: ConfigurationNode) -> T): T {
        return runtimeConfigLock.withLock {
            update(runtimeConfig)
        }
    }

    /**
     * Adds a top-level section to the context node, e.g. `secrets` for
     * `{{ secrets.<key> }}` references. Unlike values in the runtime config,
     * sections only live in memory for the duration of the execution and are
     * never persisted with the runtime configuration.
     * @param key The top-level key of the section
     * @param node The section content
     */
    fun setContextSection(key: String, node: ConfigurationNode) {
        contextSections[key] = node
    }

    /**
     * Gets the context node that contains the runtime and variables configuration.
     * @return The context node
     */
    fun getContextNode(): ConfigurationNode {
        // An async step may change the runtime configuration, such as the workflow store, while it is copied.
        val contextNode = runtimeConfigLock.withLock {
            createContextNode(runtimeConfig, resolvedVariables, timeVariables)
        }
        for ((key, section) in contextSections) {
            contextNode.node(key).set(section)
        }
        return contextNode
    }

    /**
     * Runs [update] with the root of the workflow store and returns its result, while holding the lock of
     * [withRuntimeConfig]: async steps of a workflow share the store, so every read and change of it goes through here.
     *
     * The workflow store is persisted inside the runtime configuration under `runtime.workflow-store`, so values
     * written by actions can be used by later workflow steps and by later workflow executions with the same runtime
     * configuration. [update] must not keep the node, as using it later wouldn't hold the lock.
     */
    fun <T> withWorkflowStore(update: (store: ConfigurationNode) -> T): T {
        return withRuntimeConfig { runtimeConfig ->
            val store = runtimeConfig.node(WORKFLOW_STORE_ROOT_KEY)
            update(store)
        }
    }

    /**
     * Gets a value from the context store.
     * @param key The key of the value
     * @return The value, or null if the key is not found or holds another type
     */
    inline fun <reified T : Any> get(key: String): T? {
        return get(key, T::class.javaObjectType)
    }

    /**
     * Gets a value of the given type from the context store.
     * @param key The key of the value
     * @param type The type of the value
     * @return The value, or null if the key is not found or holds another type
     */
    fun <T : Any> get(key: String, type: Class<T>): T? = store[key]?.valueAs(type)

    /**
     * Sets a value in the context store.
     * @param key The key of the value
     * @param value The value to set
     */
    fun <T : Any> set(key: String, value: T) {
        store[key] = StoredValue(value)
    }

    /**
     * A value of the context store. The store only knows it by key, so the value is only handed out as its own type.
     */
    private class StoredValue<T : Any>(private val value: T) {
        /** The value if it is a [type], otherwise null. */
        fun <R : Any> valueAs(type: Class<R>): R? = when {
            type.isInstance(value) -> type.cast(value)
            else -> null
        }
    }

    private fun createContextNode(
        runtimeConfig: ConfigurationNode,
        variables: ConfigurationNode,
        timeVariables: ConfigurationNode,
    ): ConfigurationNode {
        val contextNode = BasicConfigurationNode.root()
        contextNode.node("runtime").set(runtimeConfig)
        contextNode.node("vars").set(variables)
        contextNode.node("time").set(timeVariables)
        return contextNode
    }
}
