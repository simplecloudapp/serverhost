package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginLookup
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRequest
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginSource
import app.simplecloud.serverhost.runtime.minecraft.plugins.isPlainFileName
import app.simplecloud.serverhost.runtime.minecraft.plugins.versionedPluginFilename
import app.simplecloud.serverhost.shared.http.Downloader
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.ConfigurationPaths
import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import build.buf.gen.simplecloud.controller.v2.Plugin
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Installs the plugins of a server start into its plugins directory, from Modrinth, Hangar, Spigot or a URL, through a
 * download cache. When a plugin source can't be reached, the newest cached version is installed instead. The paths of
 * the installed plugins are added to the workflow store, so that the cleanup workflow can delete them again.
 *
 * A plugin from Modrinth, Hangar or Spigot is cached and installed under the same name in every case: the source's
 * file name with its version (see [versionedPluginFilename]).
 */
class PluginsLoadAction(
    private val downloader: Downloader,
    private val modrinth: PluginSource,
    private val hangar: PluginSource,
    private val spigot: PluginSource,
) : WorkflowAction {

    override fun getIdentifier(): String = "simplecloud/load-plugins"

    override fun execute(
        stepConfig: WorkflowStepConfig,
        parameters: ConfigurationNode,
        context: WorkflowContext,
    ): ExecutionResult {
        val plugins = context.get<Array<Plugin>>(CONTEXT_PLUGINS)
            ?: return ExecutionResult.failure("Missing required context: $CONTEXT_PLUGINS")
        val config = extractConfiguration(parameters, context)
            ?: return ExecutionResult.failure("Failed to extract configuration")

        val failure = installAll(plugins, config, context)
        return when (failure) {
            null -> ExecutionResult.success()
            else -> ExecutionResult.failure(failure.message)
        }
    }

    // Installs the plugins in order and records each installed one. Stops at the first required plugin that fails.
    private fun installAll(
        plugins: Array<Plugin>,
        config: PluginConfig,
        context: WorkflowContext,
    ): LoadResult.Failure? {
        for (plugin in plugins) {
            val result = loadPlugin(plugin, config)
            when (result) {
                is LoadResult.Failure -> return result
                is LoadResult.Installed -> recordInstalledPath(context, result.destinationPath)
                LoadResult.Skipped -> Unit
            }
        }
        return null
    }

    private fun recordInstalledPath(context: WorkflowContext, destinationPath: String) {
        context.withWorkflowStore { store ->
            val pathsNode = ConfigurationPaths.nodeAt(store, WORKFLOW_STORE_PLUGIN_PATHS)
            val recordedPaths = pathsNode.getList(String::class.java).orEmpty()
            val updatedPaths = (recordedPaths + destinationPath).distinct()
            pathsNode.setList(String::class.java, updatedPaths)
        }
    }

    // Returns null, after logging which, when parameters are missing.
    private fun extractConfiguration(parameters: ConfigurationNode, context: WorkflowContext): PluginConfig? {
        val missingParameters = REQUIRED_PARAMETERS.filter { key -> parameters.node(key).string == null }
        if (missingParameters.isNotEmpty()) {
            logger.error("Missing required parameters: ${missingParameters.joinToString()}")
            return null
        }
        val contextNode = context.getContextNode()
        return PluginConfig(
            minecraftVersion = readParameter(parameters, PARAM_MINECRAFT_VERSION, contextNode),
            platform = readParameter(parameters, PARAM_PLATFORM, contextNode),
            pluginsDir = readParameter(parameters, PARAM_PLUGINS_DIR, contextNode),
            cacheDir = readParameter(parameters, PARAM_CACHE_DIR, contextNode),
            type = readParameter(parameters, PARAM_TYPE, contextNode),
        )
    }

    // The parameter [key] with its placeholders filled in from [contextNode]; extractConfiguration checked that it is
    // present.
    private fun readParameter(parameters: ConfigurationNode, key: String, contextNode: ConfigurationNode): String {
        val value = parameters.node(key).string.orEmpty()
        return ConfigurationUtils.translateString(value, contextNode)
    }

    // Any failure fails the plugin, so that an optional plugin never stops a server. A failure is logged once: here
    // for an optional plugin, and by the workflow executor with the step's result for a required one.
    @Suppress("TooGenericExceptionCaught") // whatever loading a plugin throws, an optional plugin is skipped
    private fun loadPlugin(plugin: Plugin, config: PluginConfig): LoadResult {
        val result = try {
            loadBySourceType(plugin, config)
        } catch (exception: Exception) {
            LoadResult.Failure("Loading plugin ${plugin.name} failed: $exception")
        }
        return when {
            result is LoadResult.Failure && !plugin.required -> {
                logger.warn("Skipping optional plugin ${plugin.name}: ${result.message}")
                LoadResult.Skipped
            }

            else -> result
        }
    }

    private fun loadBySourceType(plugin: Plugin, config: PluginConfig): LoadResult {
        return when (plugin.sourceType) {
            SOURCE_TYPE_MODRINTH -> loadFromSource(plugin, config, modrinth)
            SOURCE_TYPE_HANGAR -> loadFromSource(plugin, config, hangar)
            SOURCE_TYPE_SPIGOT -> loadFromSource(plugin, config, spigot)
            SOURCE_TYPE_URL -> loadUrlPlugin(plugin, config)
            else -> LoadResult.Failure("Unsupported plugin source type: ${plugin.sourceType} for plugin ${plugin.name}")
        }
    }

    // Asks [source] for the plugin's release and installs it through the cache, or the newest cached version if the
    // source has none or can't be asked. A request the source can't use fails the plugin.
    private fun loadFromSource(plugin: Plugin, config: PluginConfig, source: PluginSource): LoadResult {
        val request = PluginRequest(
            project = plugin.sourceValue,
            minecraftVersion = resolveMinecraftVersion(plugin, config),
            serverSoftware = config.platform,
            pluginName = plugin.name,
        )
        val cacheFolder = source.cacheFolder(request)
        val cacheDirectory = pluginCacheDirectory(plugin, config, cacheFolder)
            ?: return LoadResult.Failure(
                "Plugin ${plugin.name} can't be cached: its project, or the software or version it is looked up for, " +
                    "isn't a plain folder name (${plugin.sourceValue}/$cacheFolder)",
            )
        val lookup = lookUpRelease(source, request)
        return when (lookup) {
            is PluginLookup.Invalid -> LoadResult.Failure(lookup.reason)

            is PluginLookup.Unavailable -> installNewestCachedVersion(plugin, config, cacheDirectory, lookup.reason)

            is PluginLookup.Found -> {
                val release = lookup.release
                val filename = versionedPluginFilename(release.fileName, release.version)
                val download = PluginDownload(release.downloadUrl, File(cacheDirectory, filename))
                downloadIntoCacheAndInstall(plugin, config, download)
            }
        }
    }

    // A lookup that fails in an unexpected way counts as unavailable too, so the newest cached version is installed
    // or an optional plugin is skipped: an optional plugin must never stop a server.
    @Suppress("TooGenericExceptionCaught") // whatever a plugin repository's lookup throws, the cache is tried
    private fun lookUpRelease(source: PluginSource, request: PluginRequest): PluginLookup = try {
        source.findRelease(request)
    } catch (exception: Exception) {
        PluginLookup.Unavailable("the lookup failed: $exception")
    }

    // A URL has no version, so its cache key is a hash of the URL, and there is no other version to fall back to.
    private fun loadUrlPlugin(plugin: Plugin, config: PluginConfig): LoadResult {
        val url = plugin.sourceValue
        if (!isHttpUrl(url)) {
            // Names no part of the URL: its user info, query or fragment may hold a secret such as a token.
            val reason = "only http and https URLs can be downloaded"
            return LoadResult.Failure("Invalid URL for plugin ${plugin.name}: $reason")
        }

        val filename = urlPluginFilename(plugin, url)
            ?: return LoadResult.Failure(
                "The URL of plugin ${plugin.name} names no jar file, and the plugin name can't be used as the file " +
                    "name: it is blank, . or .., or contains /, \\ or NUL",
            )
        val cacheDirectory = File(config.cacheDir, "plugins/${plugin.sourceType}/${hashUrl(url)}")
        val cacheFile = File(cacheDirectory, filename)
        if (!cacheFile.exists()) {
            logger.info("Downloading plugin ${plugin.name} from URL to cache")
            try {
                downloader.download(url, cacheFile)
            } catch (e: IOException) {
                return LoadResult.Failure("Failed to download plugin ${plugin.name} from URL: ${e.message}")
            }
        }
        val destinationPath = install(cacheFile, config)
        return LoadResult.Installed(destinationPath)
    }

    /**
     * The Minecraft version a plugin is looked up for at its source: [Plugin.version], the Minecraft version the
     * plugin assignment forces, if it is set, otherwise the server's Minecraft version, or none for a proxy.
     */
    private fun resolveMinecraftVersion(plugin: Plugin, config: PluginConfig): String {
        val pluginVersionSet = plugin.hasVersion() && plugin.version.isNotBlank()
        val proxy = config.type.lowercase() == "proxy"
        return when {
            pluginVersionSet -> plugin.version
            proxy -> ""
            else -> config.minecraftVersion
        }
    }

    // Holds every cached version of a plugin that its source finds for [cacheFolder] (see PluginSource.cacheFolder).
    // Null if a folder name in its path isn't a plain file name (see isPlainFileName): the project, the software and
    // the version come from the blueprint, and none of them may lead out of the plugin cache. An empty name, such as
    // that of a blank software, adds no folder, as it always did.
    private fun pluginCacheDirectory(plugin: Plugin, config: PluginConfig, cacheFolder: String): File? {
        val sourceFolderNames = cacheFolder.split('/')
        val folderNames = listOf(plugin.sourceType, plugin.sourceValue) + sourceFolderNames
        val nonEmptyFolderNames = folderNames.filter { name -> name.isNotEmpty() }
        val plainFolderNames = nonEmptyFolderNames.all { name -> isPlainFileName(name) }
        val relativePath = nonEmptyFolderNames.joinToString("/")
        return when {
            plainFolderNames -> File(config.cacheDir, "plugins/$relativePath")
            else -> null
        }
    }

    private fun downloadIntoCacheAndInstall(
        plugin: Plugin,
        config: PluginConfig,
        download: PluginDownload,
    ): LoadResult {
        val cached = download.cacheFile.exists()
        return when {
            cached -> {
                logger.info("Using cached plugin ${plugin.name} from ${plugin.sourceType}")
                LoadResult.Installed(install(download.cacheFile, config))
            }

            else -> downloadAndInstall(plugin, config, download)
        }
    }

    // Installs the newest cached version instead when the download fails in any way.
    @Suppress("TooGenericExceptionCaught") // whatever the download throws, the cache is tried
    private fun downloadAndInstall(plugin: Plugin, config: PluginConfig, download: PluginDownload): LoadResult {
        logger.info("Downloading plugin ${plugin.name} from ${plugin.sourceType} to cache")
        try {
            downloader.download(download.url, download.cacheFile)
        } catch (exception: Exception) {
            val whyNotFromSource = "the download failed: $exception"
            return installNewestCachedVersion(plugin, config, download.cacheFile.parentFile, whyNotFromSource)
        }
        return LoadResult.Installed(install(download.cacheFile, config))
    }

    // [whyNotFromSource] says why the source's release isn't installed; the warning names it if a version is cached,
    // the failure if none is.
    private fun installNewestCachedVersion(
        plugin: Plugin,
        config: PluginConfig,
        cacheDirectory: File,
        whyNotFromSource: String,
    ): LoadResult {
        val cachedJars = cacheDirectory.listFiles(::isJarFile).orEmpty()
        val newestJar = cachedJars.maxByOrNull { jar -> jar.lastModified() }
            ?: return LoadResult.Failure("No cached version available for plugin ${plugin.name}: $whyNotFromSource")
        logger.warn("Using cached version {} for plugin {}: {}", newestJar.name, plugin.name, whyNotFromSource)
        val destinationPath = install(newestJar, config)
        return LoadResult.Installed(destinationPath)
    }

    // Copies [cacheFile] into the plugins directory under its own name and returns the installed file's path.
    private fun install(cacheFile: File, config: PluginConfig): String {
        val target = File(config.pluginsDir, cacheFile.name)
        target.parentFile?.mkdirs()
        cacheFile.copyTo(target, overwrite = true)
        return target.toPath().toAbsolutePath().normalize().toString()
    }

    private fun isJarFile(file: File): Boolean = file.isFile && file.name.endsWith(".jar")

    private fun isHttpUrl(url: String): Boolean {
        return try {
            URI(url).scheme in HTTP_SCHEMES
        } catch (_: URISyntaxException) {
            false
        }
    }

    private fun hashUrl(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return HexFormat.of().formatHex(digest)
    }

    // The jar file name in [url], otherwise `<plugin name>.jar`; null if the plugin's name can't be used for that. The
    // name comes from the blueprint and isn't checked elsewhere, so it must be a plain file name, like a release's
    // (see isPlainFileName).
    private fun urlPluginFilename(plugin: Plugin, url: String): String? {
        val jarFilename = extractJarFilename(url)
        return when {
            jarFilename != null -> jarFilename
            isPlainFileName(plugin.name) -> "${plugin.name.lowercase()}.jar"
            else -> null
        }
    }

    // The last segment of the path of [url], an HTTP URL, if it names a jar.
    private fun extractJarFilename(url: String): String? {
        val path = URI(url).path.orEmpty()
        val lastSegment = path.substringAfterLast('/')
        return when {
            lastSegment.endsWith(".jar") -> lastSegment
            else -> null
        }
    }

    /** What loading one plugin came to. */
    private sealed interface LoadResult {
        data class Installed(val destinationPath: String) : LoadResult
        data object Skipped : LoadResult
        data class Failure(val message: String) : LoadResult
    }

    /** Where a plugin is downloaded from and cached to. */
    private data class PluginDownload(val url: String, val cacheFile: File)

    private data class PluginConfig(
        val minecraftVersion: String,
        val platform: String,
        val pluginsDir: String,
        val cacheDir: String,
        val type: String,
    )

    companion object {
        private val logger = LogManager.getLogger(PluginsLoadAction::class.java)

        private const val CONTEXT_PLUGINS = "plugins"
        private const val WORKFLOW_STORE_PLUGIN_PATHS = "plugins.downloaded-paths"

        private const val PARAM_MINECRAFT_VERSION = "minecraft-version"
        private const val PARAM_PLATFORM = "platform"
        private const val PARAM_PLUGINS_DIR = "plugins-dir"
        private const val PARAM_CACHE_DIR = "cache-dir"
        private const val PARAM_TYPE = "type"
        private val REQUIRED_PARAMETERS = listOf(
            PARAM_MINECRAFT_VERSION,
            PARAM_PLATFORM,
            PARAM_PLUGINS_DIR,
            PARAM_CACHE_DIR,
            PARAM_TYPE,
        )

        private const val SOURCE_TYPE_MODRINTH = "MODRINTH"
        private const val SOURCE_TYPE_SPIGOT = "SPIGOT"
        private const val SOURCE_TYPE_HANGAR = "HANGAR"
        private const val SOURCE_TYPE_URL = "URL"
        private val HTTP_SCHEMES = setOf("http", "https")
    }
}
