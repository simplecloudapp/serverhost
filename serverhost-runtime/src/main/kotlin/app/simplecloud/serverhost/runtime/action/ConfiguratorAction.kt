package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.configurator.ConfiguratorConfig
import app.simplecloud.serverhost.configurator.ConfiguratorExecutor
import app.simplecloud.serverhost.configurator.ConfiguratorNotFoundException
import app.simplecloud.serverhost.configurator.ConfiguratorTemplates
import app.simplecloud.serverhost.configurator.MappedConfiguratorValue
import app.simplecloud.serverhost.runtime.minecraft.ServerVersionLoader
import app.simplecloud.serverhost.runtime.minecraft.VELOCITY_SECRET_KEY
import app.simplecloud.serverhost.runtime.secrets.Sha256
import app.simplecloud.serverhost.runtime.secrets.files.PendingSecretBindings
import app.simplecloud.serverhost.runtime.secrets.files.PendingSecretValueBinding
import app.simplecloud.serverhost.runtime.secrets.files.SecretExpressionSource
import app.simplecloud.serverhost.runtime.secrets.files.SecretExpressionValues
import app.simplecloud.serverhost.runtime.secrets.files.SecretExpressions
import app.simplecloud.serverhost.runtime.secrets.files.SecretValueBinding
import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.deployment.StartServerInformation
import app.simplecloud.serverhost.runtime.server.deployment.port.DynamicPortRequirementAllocator
import app.simplecloud.serverhost.runtime.server.deployment.port.ServerPortAllocator
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import app.simplecloud.serverhost.workflows.util.StepParameters
import build.buf.gen.simplecloud.controller.v2.RuntimeType
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.io.File
import java.nio.file.Path

/**
 * Writes a server's config files with a configurator, so that the software uses the ports, forwarding secret and
 * settings of this start. The configurator is named (a local name or an HTTP(S) URL, parameter `configurator`) or given
 * inline (parameter `config`). Secret and environment placeholders stay in the files and are recorded as pending
 * bindings, which a later `simplecloud/apply-secrets` step fills in.
 */
class ConfiguratorAction(
    private val cachePath: Path,
    private val serverVersionLoader: ServerVersionLoader,
    private val configuratorExecutor: ConfiguratorExecutor,
) : WorkflowAction {

    private val logger = LogManager.getLogger(ConfiguratorAction::class.java)

    override fun getIdentifier(): String = "simplecloud/configurate"

    @Suppress("TooGenericExceptionCaught") // whatever fails, the step fails with its message
    override fun execute(
        stepConfig: WorkflowStepConfig,
        parameters: ConfigurationNode,
        context: WorkflowContext,
    ): ExecutionResult {
        return try {
            configure(parameters, context)
        } catch (e: ConfiguratorNotFoundException) {
            logger.error(e.message)
            ExecutionResult.failure(e.message)
        } catch (e: Exception) {
            logger.error("Error during configurator action", e)
            ExecutionResult.failure(e.message ?: "Configurator action failed")
        }
    }

    private fun configure(parameters: ConfigurationNode, context: WorkflowContext): ExecutionResult {
        val contextNode = context.getContextNode()
        val source = resolveSource(parameters, contextNode)
        val dirPath = parameters.node("dir").string
            ?: return ExecutionResult.failure("Missing required parameter: dir")
        val serverStartInformation = context.get<StartServerInformation>("server-start-information")
            ?: return ExecutionResult.failure("Missing required context: server-start-information")
        if (contextNode.node("secrets", VELOCITY_SECRET_KEY).string == null) {
            return ExecutionResult.failure("Missing required network secret: $VELOCITY_SECRET_KEY")
        }
        val replace = StepParameters(parameters, contextNode).boolean("replace", true)
        val directory = File(ConfigurationUtils.translateString(dirPath, contextNode))
        val placeholdersBeforeAllocation = buildConfiguratorPlaceholders(serverStartInformation)

        val requiredDynamicPorts = loadConfig(source, placeholdersBeforeAllocation).requires.dynamicPorts
        val allocator = context.get<DynamicPortRequirementAllocator>(
            DynamicPortRequirementAllocator.WORKFLOW_CONTEXT_KEY,
        )
        val unallocatedPorts = requiredDynamicPorts.keys - serverStartInformation.dynamicPorts.keys
        // Ports can only be allocated while the server is prepared, which provides the allocator.
        if (unallocatedPorts.isNotEmpty() && allocator == null) {
            return ExecutionResult.failure(
                "Configurator '${source.name}' requires dynamic ports that cannot be allocated outside server " +
                    "preparation: ${unallocatedPorts.joinToString()}",
            )
        }
        if (requiredDynamicPorts.isNotEmpty()) {
            allocator?.allocate(requiredDynamicPorts)
            recordDynamicPorts(serverStartInformation, context)
        }

        // A new copy of the context, which includes the dynamic ports recorded above.
        val configuratorContext = context.getContextNode()
        val secrets = SecretExpressionValues.fromContext(configuratorContext)
        val deferredSecretContext = createDeferredSecretContext(configuratorContext)
        logger.info("Configuring server in $directory, using ${source.name} configurator")
        // Loaded again with the dynamic ports allocated above, which the first load could not resolve yet.
        val placeholders = buildConfiguratorPlaceholders(serverStartInformation)
        val config = loadConfig(source, placeholders)
        val templates = DeferredSecretTemplates(deferredSecretContext, secrets, source.name)
        val mappedValues = configuratorExecutor.configurate(config, directory, replace, templates) {
            findServerJar(serverStartInformation)
        }

        val valuesWithSecrets = mappedValues.filter { mappedValue -> hasSecretReferences(mappedValue) }
        val pendingSecretBindings = valuesWithSecrets.map { mappedValue -> pendingBinding(mappedValue, secrets) }
        PendingSecretBindings.add(context, pendingSecretBindings)
        return ExecutionResult.success()
    }

    // Checks that exactly one source is given, then loads a named configurator's content once.
    private fun resolveSource(parameters: ConfigurationNode, contextNode: ConfigurationNode): ConfiguratorSource {
        val configuratorNode = parameters.node("configurator")
        val inlineConfig = parameters.node("config")
        require(configuratorNode.virtual() != inlineConfig.virtual()) {
            "Specify exactly one of configurator or config"
        }
        return when {
            configuratorNode.virtual() -> resolveInlineSource(inlineConfig)
            else -> resolveNamedSource(configuratorNode, contextNode)
        }
    }

    private fun resolveInlineSource(inlineConfig: ConfigurationNode): ConfiguratorSource.Inline {
        require(inlineConfig.isMap) { "Inline configurator config must be a YAML mapping" }
        return ConfiguratorSource.Inline(inlineConfig)
    }

    private fun resolveNamedSource(
        configuratorNode: ConfigurationNode,
        contextNode: ConfigurationNode,
    ): ConfiguratorSource.Named {
        val configurator = requireNotNull(configuratorNode.string) {
            "Configurator must be a local name or an HTTP(S) URL"
        }
        require(configurator.isNotBlank()) { "Configurator must not be blank" }
        val name = ConfigurationUtils.translateString(configurator, contextNode)
        val loaded = configuratorExecutor.loadContent(name)
        return ConfiguratorSource.Named(loaded.nameInMessages, loaded.content)
    }

    private fun loadConfig(source: ConfiguratorSource, placeholders: Map<String, String>): ConfiguratorConfig {
        return when (source) {
            is ConfiguratorSource.Named ->
                configuratorExecutor.loadConfig(source.content, placeholders, FORWARDING_SECRET_PLACEHOLDER)

            is ConfiguratorSource.Inline ->
                configuratorExecutor.loadConfig(source.config, placeholders, FORWARDING_SECRET_PLACEHOLDER)
        }
    }

    // Makes the dynamic ports available to later steps, under `runtime.dynamic-ports` and as properties.
    private fun recordDynamicPorts(serverStartInformation: StartServerInformation, context: WorkflowContext) {
        context.withRuntimeConfig { runtimeConfig ->
            for ((name, selectedPort) in serverStartInformation.dynamicPorts) {
                runtimeConfig.node("dynamic-ports", name).set(selectedPort)
                runtimeConfig.node("properties", ServerPortAllocator.resolvedPropertyName(name)).set(selectedPort)
            }
        }
    }

    // A configurator may read the server jar, which binaries and Java servers from an archive don't have.
    private fun findServerJar(serverStartInformation: StartServerInformation): File? {
        val blueprint = serverStartInformation.startServerRequest.baseConfig().sourceConfig.blueprint
        val serverUrl = blueprint.serverUrl
        val isJavaServer = blueprint.runtime.type == RuntimeType.RUNTIME_TYPE_JAVA
        val hasJar = isJavaServer && !serverVersionLoader.isJavaServerArchive(serverUrl)
        return when {
            hasJar -> serverVersionLoader.findOrDownloadServerJar(cachePath, serverUrl)
            else -> null
        }
    }

    /** Where the configurator's config comes from, decided once from the step's parameters. */
    private sealed interface ConfiguratorSource {
        /** The source's name in messages. */
        val name: String

        /** A local or URL configurator, with its content loaded. */
        data class Named(override val name: String, val content: String) : ConfiguratorSource

        /** A config given inline as the step's `config` parameter. */
        data class Inline(val config: ConfigurationNode) : ConfiguratorSource {
            override val name: String = "inline config"
        }
    }

    /**
     * Resolves the templates of a configurator's values and paths against [deferredSecretContext], whose secret and
     * environment values are their own placeholders, so those placeholders stay in the files.
     */
    private class DeferredSecretTemplates(
        private val deferredSecretContext: ConfigurationNode,
        private val secrets: SecretExpressionValues,
        private val sourceName: String,
    ) : ConfiguratorTemplates {

        // Each secret and environment placeholder that stays must have a value, so that the apply-secrets step can
        // fill it in.
        override fun resolveValue(value: String): String {
            val resolvedValue = ConfigurationUtils.translateString(value, deferredSecretContext)
            val references = SecretExpressions.references(resolvedValue)
            val missingSecrets = references.filter { reference -> secrets[reference] == null }
            require(missingSecrets.isEmpty()) {
                "Missing values required by configurator '$sourceName': ${missingSecrets.distinct().joinToString()}"
            }
            return resolvedValue
        }

        override fun resolvePath(path: String): String {
            val resolvedPath = ConfigurationUtils.translateString(path, deferredSecretContext)
            require(SecretExpressions.references(resolvedPath).isEmpty()) {
                "Secret and environment placeholders are not supported in configurator file paths"
            }
            return resolvedPath
        }
    }
}

// Configurators see the forwarding secret only as this placeholder; the apply-secrets step fills it in.
private const val FORWARDING_SECRET_PLACEHOLDER = "{{ secrets.$VELOCITY_SECRET_KEY }}"

/**
 * The values of a configurator's `%name%` placeholders for a server: its port, group, memory and properties, the
 * allocated dynamic ports among them.
 */
internal fun buildConfiguratorPlaceholders(information: StartServerInformation): Map<String, String> {
    val request = information.startServerRequest
    val baseConfig = request.baseConfig()
    return buildMap {
        put("port", information.port.toString())
        put("group", baseConfig.name)
        put("numerical-id", request.numericalId.toString())
        put("type", baseConfig.type.toString())
        put("min-memory", baseConfig.minMemory.toString())
        put("max-memory", baseConfig.maxMemory.toString())
        put("max-players", baseConfig.maxPlayers.toString())
        putAll(information.resolvedProperties)
    }
}

// A copy of [contextNode] whose secret, environment and forwarding secret values are their own placeholders, so that
// configurators write the placeholders instead of the values.
private fun createDeferredSecretContext(contextNode: ConfigurationNode): ConfigurationNode {
    val deferredContext = contextNode.copy()
    for (source in SecretExpressionSource.entries) {
        for ((key, node) in deferredContext.node(source.contextSection).childrenMap()) {
            node.set("{{ ${source.contextSection}.$key }}")
        }
    }
    deferredContext.node("configurator", "forwarding-secret").set(FORWARDING_SECRET_PLACEHOLDER)
    return deferredContext
}

private fun hasSecretReferences(mappedValue: MappedConfiguratorValue): Boolean =
    SecretExpressions.references(mappedValue.mappedValue).isNotEmpty()

// Runtime and configurator placeholders are resolved in the template value; secret and environment placeholders
// remain.
private fun pendingBinding(
    mappedValue: MappedConfiguratorValue,
    secrets: SecretExpressionValues,
): PendingSecretValueBinding {
    val materializedValue = SecretExpressions.resolve(mappedValue.mappedValue, secrets)
    val binding = SecretValueBinding(
        type = mappedValue.type,
        configurationPath = mappedValue.configurationPath,
        templateValue = mappedValue.mappedValue,
        materializedValueSha256 = Sha256.hex(materializedValue),
        secretKeys = SecretExpressions.keys(mappedValue.mappedValue),
    )
    return PendingSecretValueBinding(mappedValue.file.toPath(), binding)
}
