package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.shared.http.Downloader
import app.simplecloud.serverhost.shared.http.nameInMessages
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.spongepowered.configurate.CommentedConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.ConfigurationOptions
import org.spongepowered.configurate.kotlin.objectMapper
import org.spongepowered.configurate.kotlin.objectMapperFactory
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Loads configurators and writes the files they describe: remote ones through [remoteCache], named ones from
 * `<name>.yml` in [configuratorsDirectory].
 */
class ConfiguratorExecutor(
    private val remoteCache: RemoteConfiguratorCache,
    private val downloader: Downloader,
    private val configuratorsDirectory: Path,
) {

    private val configOptions = ConfigurationOptions.defaults().serializers { builder ->
        builder.registerAnnotatedObjects(objectMapperFactory())
    }

    /**
     * The configurator [configurator] with its YAML text: an HTTP(S) URL is loaded through the remote cache, any other
     * name from `<name>.yml` below the configurators directory. Throws [ConfiguratorNotFoundException] if that local
     * file doesn't exist, and another exception if the name uses another URL scheme or leads outside the directory, or
     * if a remote configurator can't be loaded.
     */
    fun loadContent(configurator: String): LoadedConfigurator {
        return when {
            configurator.startsWith("http://", ignoreCase = true) ||
                configurator.startsWith("https://", ignoreCase = true) -> loadRemoteContent(configurator)

            configurator.contains("://") -> error("Configurator URLs must use HTTP or HTTPS")

            else -> LoadedConfigurator(configurator, loadLocalContent(configurator))
        }
    }

    /**
     * Writes the operations of [config] below [destination], in order, and returns the string values they wrote,
     * before and after [templates] resolved them. An operation's path, with its templates resolved, must stay below
     * [destination]. Operations whose file exists while [replace] is false are skipped and contribute no values.
     * [jarProvider] finds the server jar that holds the defaults of a missing file. Throws a
     * [ConfiguratorOperationException] naming the operation if anything in it fails; the operations before it stay
     * written.
     */
    fun configurate(
        config: ConfiguratorConfig,
        destination: File,
        replace: Boolean,
        templates: ConfiguratorTemplates,
        jarProvider: () -> File?,
    ): List<MappedConfiguratorValue> {
        val target = OperationTarget(destination, replace, templates, jarProvider)
        return buildList {
            for ((index, operation) in config.operations.withIndex()) {
                addAll(configurateOperationNamingFailure(index + 1, operation, target))
            }
        }
    }

    /**
     * Parses a configurator's YAML [content] after replacing its `%name%` placeholders (see
     * [ConfiguratorPlaceholderMapper]).
     */
    fun loadConfig(
        content: String,
        placeholders: Map<String, String>,
        forwardingSecret: String,
    ): ConfiguratorConfig {
        val mappedContent = ConfiguratorPlaceholderMapper.map(content, placeholders, forwardingSecret)
        val node = YamlConfigurationLoader.builder().defaultOptions(configOptions).buildAndLoadString(mappedContent)
        val config = requireNotNull(objectMapper<ConfiguratorConfig>().load(node)) {
            "Invalid configurator configuration"
        }
        return config.copy(operations = config.operations.map(VelocityVersionPlaceholderMigration::migrate))
    }

    /** Reads an inline configurator [node] after replacing the `%name%` placeholders in its strings. */
    fun loadConfig(
        node: ConfigurationNode,
        placeholders: Map<String, String>,
        forwardingSecret: String,
    ): ConfiguratorConfig {
        require(node.isMap) { "Inline configurator config must be a YAML mapping" }
        val mappedNode = CommentedConfigurationNode.root(configOptions).from(node)
        mapStringValuesInPlace(
            mappedNode,
            { value -> ConfiguratorPlaceholderMapper.map(value, placeholders, forwardingSecret) },
            emptyList(),
            ::listOf,
        )
        val config = objectMapper<ConfiguratorConfig>().load(mappedNode)
        return config.copy(operations = config.operations.map(VelocityVersionPlaceholderMigration::migrate))
    }

    // Loads first, so that a URL that isn't valid fails with the cache's message, which doesn't quote it.
    private fun loadRemoteContent(url: String): LoadedConfigurator {
        val content = remoteCache.load(url)
        val shownUrl = url.toHttpUrl().nameInMessages()
        return LoadedConfigurator(shownUrl, content)
    }

    // A leading '/' is looked up below the directory too, as it always was; a name leading outside it fails.
    private fun loadLocalContent(configurator: String): String {
        val file = resolveBelow(configuratorsDirectory, "$configurator.yml")
        return when {
            Files.exists(file) -> Files.readString(file)
            else -> throw ConfiguratorNotFoundException("Configurator not found: $configurator (looked for $file)")
        }
    }

    // The message names operation number [number], so a failed step says which operation failed.
    @Suppress("TooGenericExceptionCaught") // every failure of an operation is reported with the operation's name
    private fun configurateOperationNamingFailure(
        number: Int,
        operation: ConfigEntry,
        target: OperationTarget,
    ): List<MappedConfiguratorValue> {
        return try {
            configurateOperation(operation, target)
        } catch (exception: Exception) {
            val operationName = "Configurator operation $number (${operation.type} file '${operation.path}')"
            throw ConfiguratorOperationException("$operationName: ${exception.message}", exception)
        }
    }

    // An operation whose file exists while replace is false is skipped.
    private fun configurateOperation(operation: ConfigEntry, target: OperationTarget): List<MappedConfiguratorValue> {
        val resolvedPath = target.templates.resolvePath(operation.path)
        val destinationFile = resolveBelow(target.destination.toPath(), resolvedPath).toFile()
        val skipped = destinationFile.exists() && !target.replace
        return when {
            skipped -> emptyList()
            else -> writeOperation(operation, destinationFile, target)
        }
    }

    /** Writes [operation] to [destinationFile] and returns the string values it wrote. */
    private fun writeOperation(
        operation: ConfigEntry,
        destinationFile: File,
        target: OperationTarget,
    ): List<MappedConfiguratorValue> {
        val format = operation.type.format
        val mappedData = operation.data.copy()
        val resolveValue = target.templates::resolveValue
        val mappedStrings = mapStringValuesInPlace(mappedData, resolveValue, emptyList(), format::keyPath)
        val defaults = operation.defaults
        if (defaults != null) {
            ConfiguratorDefaults.createIfMissing(destinationFile, defaults, downloader, target.jarProvider)
        }
        Files.createDirectories(destinationFile.parentFile.toPath())
        format.write(mappedData, destinationFile)
        return mappedStrings.map { mappedString -> mappedValue(destinationFile, operation.type, mappedString) }
    }

    private fun mappedValue(
        file: File,
        type: ConfiguratorType,
        mappedString: MappedStringValue,
    ): MappedConfiguratorValue = MappedConfiguratorValue(
        file = file,
        type = type,
        configurationPath = mappedString.path,
        sourceValue = mappedString.sourceValue,
        mappedValue = mappedString.mappedValue,
    )

    /** Where and how the operations of one [configurate] call are written. */
    private class OperationTarget(
        val destination: File,
        val replace: Boolean,
        val templates: ConfiguratorTemplates,
        val jarProvider: () -> File?,
    )

    /**
     * Replaces every string below [node] with its mapping and returns the strings before and after, in order, at
     * their path in the written file; [keyPath] gives the path segments a key is written to.
     */
    private fun mapStringValuesInPlace(
        node: ConfigurationNode,
        placeholderMapper: (String) -> String,
        path: List<String>,
        keyPath: (String) -> List<String>,
    ): List<MappedStringValue> {
        return when {
            node.isMap -> node.childrenMap().flatMap { (key, child) ->
                mapStringValuesInPlace(child, placeholderMapper, path + keyPath(key.toString()), keyPath)
            }

            node.isList -> node.childrenList().flatMapIndexed { index, child ->
                mapStringValuesInPlace(child, placeholderMapper, path + index.toString(), keyPath)
            }

            node.raw() is String -> {
                val before = requireNotNull(node.string)
                val after = placeholderMapper(before)
                node.set(after)
                // Unchanged values are returned too: a deliberately deferred
                // secret expression maps to itself until the final render step.
                listOf(MappedStringValue(path, before, after))
            }

            else -> emptyList()
        }
    }
}
