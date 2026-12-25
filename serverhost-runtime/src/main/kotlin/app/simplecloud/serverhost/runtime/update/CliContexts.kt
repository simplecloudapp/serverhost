package app.simplecloud.serverhost.runtime.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.apache.logging.log4j.LogManager
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * The contexts of the SimpleCloud CLI, from its `~/.config/simplecloud/config.json`. Without `--context`, the CLI acts
 * on the installation of its active context, which needn't be the one of this serverhost.
 */
internal object CliContexts {

    private val logger = LogManager.getLogger(CliContexts::class.java)

    /**
     * The name of the CLI context whose installation is [installationDirectory], from the CLI config in [home]; `null`
     * if no context has it or the config can't be read. The active context wins when several have it.
     */
    fun findContextOf(installationDirectory: Path, home: String?): String? {
        if (home == null) {
            logger.warn("HOME is not set, so the CLI config can't be found")
            return null
        }

        val configFile = Path.of(home, ".config", "simplecloud", "config.json")
        val config = readConfig(configFile) ?: return null
        val installationDirectories = readInstallationDirectories(config)
        val installation = resolveRealPath(installationDirectory)
        val matchingDirectories = installationDirectories.filterValues { directory ->
            isSameDirectory(directory, installation)
        }
        val matchingContexts = matchingDirectories.keys
        val activeContext = readStringValue(config["currentContext"])
        return when (activeContext) {
            in matchingContexts -> activeContext
            else -> matchingContexts.firstOrNull()
        }
    }

    /**
     * The [quoteContextArgument] of [context]. Without a context there is none, and the CLI runs in its active context.
     */
    fun buildContextArguments(context: String?): List<String> {
        if (context == null) {
            logger.warn("No CLI context found for this installation; the CLI runs in its active context")
            return emptyList()
        }

        logger.info("Running the CLI in context '{}', the context of this installation", context)
        return listOf(quoteContextArgument(context))
    }

    /** `--context=<[context]>` quoted for `sh -c`. */
    internal fun quoteContextArgument(context: String): String = "'--context=${context.replace("'", "'\\''")}'"

    // `null` if the file can't be read or parsed, which is logged, or holds no JSON object.
    private fun readConfig(configFile: Path): JsonObject? {
        return try {
            val config = Files.readString(configFile)
            val element = Json.parseToJsonElement(config)
            element as? JsonObject
        } catch (e: IOException) {
            logger.warn("Could not read the CLI config {}: {}", configFile, e.toString())
            null
        } catch (e: IllegalArgumentException) {
            // Not JSON: a SerializationException is an IllegalArgumentException.
            logger.warn("Could not parse the CLI config {}", configFile, e)
            null
        }
    }

    /**
     * The installation directory of each context in [config] that has one, by context name.
     */
    internal fun readInstallationDirectories(config: JsonObject): Map<String, String> {
        val contexts = config["contexts"] as? JsonObject ?: return emptyMap()
        return buildMap {
            for ((name, context) in contexts) {
                val contextObject = context as? JsonObject
                val directory = readStringValue(contextObject?.get("installationDir"))
                if (name.isNotBlank() && directory != null) put(name, directory)
            }
        }
    }

    private fun readStringValue(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        return primitive.contentOrNull
    }

    /**
     * The folder the CLI reads its config from: HOME in [environment], or null if it isn't set. Unlike the lookup of
     * `~/.bun/bin`, this doesn't fall back to Java's `user.home`: without HOME, the CLI doesn't read the config there.
     */
    fun findCliHome(environment: Map<String, String>): String? {
        val home = environment["HOME"]
        return when {
            home.isNullOrBlank() -> null
            else -> home
        }
    }

    private fun isSameDirectory(directory: String, installation: Path): Boolean {
        return try {
            resolveRealPath(Path.of(directory)) == installation
        } catch (e: InvalidPathException) {
            logger.debug("Ignoring invalid installation directory '{}'", directory, e)
            false
        }
    }

    // Symlinks resolved, so a directory configured through a link still matches.
    private fun resolveRealPath(path: Path): Path {
        return try {
            path.toRealPath()
        } catch (ignored: IOException) {
            path.toAbsolutePath().normalize()
        }
    }
}
