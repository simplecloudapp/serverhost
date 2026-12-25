package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.runtime.minecraft.PlatformMapper
import app.simplecloud.serverhost.runtime.minecraft.plugins.hangar.HangarPluginSource
import app.simplecloud.serverhost.runtime.minecraft.plugins.modrinth.ModrinthPluginSource
import app.simplecloud.serverhost.runtime.minecraft.plugins.spigot.SpigetPluginSource
import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import app.simplecloud.serverhost.runtime.test.testDownloader
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import app.simplecloud.serverhost.workflows.util.ConfigurationPaths
import build.buf.gen.simplecloud.controller.v2.Plugin
import com.sun.net.httpserver.HttpServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PluginsLoadActionTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `downloads url plugins once into the cache and records their paths`() {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/files/Example.jar") { exchange ->
            requests.incrementAndGet()
            val bytes = "plugin".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/files/Example.jar"
            val context = context(urlPlugin("Example", url))
            downloadedPaths(context).setList(String::class.java, listOf("/existing.jar"))
            val action = action()

            assertTrue(action.execute(WorkflowStepConfig(), parameters(), context).success)
            assertTrue(action.execute(WorkflowStepConfig(), parameters(), context).success)

            val cached = directory.resolve("cache/plugins/URL/${sha256(url)}/Example.jar")
            val installed = directory.resolve("plugins/Example.jar").toAbsolutePath().normalize()
            assertEquals("plugin", cached.readText())
            assertEquals("plugin", installed.readText())
            assertEquals(1, requests.get())
            assertEquals(
                listOf("/existing.jar", installed.toString()),
                downloadedPaths(context).getList(String::class.java),
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `skips optional plugins that cannot be loaded`() {
        val context = context(urlPlugin("Optional", "ftp://example.com/optional.jar", required = false))

        val result = action().execute(WorkflowStepConfig(), parameters(), context)

        assertTrue(result.success)
        assertEquals(emptyList(), downloadedPaths(context).getList(String::class.java))
    }

    // The failure names no part of the URL, whose user info, query or fragment may hold a secret.
    @Test
    fun `fails on the first required plugin that cannot be loaded`() {
        val context = context(
            urlPlugin("Broken", "ftp://user:password@example.com/broken.jar?token=secret#fragment"),
            urlPlugin("Unknown", "unused").toBuilder().setSourceType("OTHER").build(),
        )

        val result = action().execute(WorkflowStepConfig(), parameters(), context)

        assertFalse(result.success)
        val expected = "Invalid URL for plugin Broken: only http and https URLs can be downloaded"
        assertEquals(expected, result.errorMessage)
        assertTrue(downloadedPaths(context).virtual())
    }

    // The cleanup workflow deletes the recorded plugins, so the ones installed before the failure must be recorded too.
    @Test
    fun `records the plugins installed before a required plugin fails`() {
        withFileServer(mapOf("/files/First.jar" to "first")) { urlOf ->
            val context = context(
                urlPlugin("First", urlOf("/files/First.jar")),
                urlPlugin("Broken", "ftp://example.com/broken.jar"),
            )

            val result = action().execute(WorkflowStepConfig(), parameters(), context)

            val installed = directory.resolve("plugins/First.jar").toAbsolutePath().normalize()
            assertFalse(result.success)
            assertEquals(listOf(installed.toString()), downloadedPaths(context).getList(String::class.java))
        }
    }

    @Test
    fun `fails when a required parameter is missing`() {
        val parameters = YamlConfigurationLoader.builder().buildAndLoadString("platform: paper")

        val result = action().execute(WorkflowStepConfig(), parameters, context())

        assertFalse(result.success)
        assertEquals("Failed to extract configuration", result.errorMessage)
    }

    @Test
    fun `installs a Modrinth plugin under the same name online and from the cache when Modrinth is down`() {
        withFileServer(mapOf("/files/Plugin.jar" to "plugin")) { fileUrl ->
            val onlinePluginsDir = directory.resolve("online-plugins")
            val offlinePluginsDir = directory.resolve("offline-plugins")
            val modrinthUp = pluginApi { 200 to modrinthVersions(fileUrl("/files/Plugin.jar"), "Plugin.jar", "1.2.3") }
            val modrinthDown = pluginApi { 503 to "{}" }

            val onlineResult = action(modrinthUp).execute(
                WorkflowStepConfig(),
                parameters(onlinePluginsDir),
                context(modrinthPlugin("example")),
            )
            val offlineResult = action(modrinthDown).execute(
                WorkflowStepConfig(),
                parameters(offlinePluginsDir),
                context(modrinthPlugin("example")),
            )

            assertTrue(onlineResult.success, onlineResult.errorMessage)
            assertTrue(offlineResult.success, offlineResult.errorMessage)
            assertEquals(listOf("Plugin-1.2.3.jar"), fileNames(onlinePluginsDir))
            assertEquals(listOf("Plugin-1.2.3.jar"), fileNames(offlinePluginsDir))
        }
    }

    @Test
    fun `caches a Hangar plugin of a Purpur server under the mapped software`() {
        withFileServer(mapOf("/files/Plugin.jar" to "plugin")) { fileUrl ->
            directory.resolve("platform-mappings.yml").writeText("platforms:\n  purpur: paper\n")
            val hangarUp = pluginApi { 200 to hangarVersions(fileUrl("/files/Plugin.jar"), "Plugin.jar", "1.0") }

            val result = action(hangarUp).execute(
                WorkflowStepConfig(),
                parameters(platform = "purpur"),
                context(hangarPlugin("example")),
            )

            assertTrue(result.success, result.errorMessage)
            val cachedPlugin = directory.resolve("cache/plugins/HANGAR/example/paper/1.21/Plugin-1.0.jar")
            assertEquals("plugin", cachedPlugin.readText())
        }
    }

    @Test
    fun `fails when Modrinth is down and no version is cached`() {
        val modrinthDown = pluginApi { 503 to "{}" }

        val result = action(
            modrinthDown,
        ).execute(WorkflowStepConfig(), parameters(), context(modrinthPlugin("example")))

        assertFalse(result.success)
        val versionsUrl = "https://api.modrinth.com/v2/project/example/version" +
            "?loaders=%5B%22paper%22%5D&game_versions=%5B%221.21%22%5D"
        val expected = "No cached version available for plugin example: " +
            "Modrinth could not be asked: $versionsUrl answered HTTP 503"
        assertEquals(expected, result.errorMessage)
    }

    // A project removed from Modrinth keeps working with the version cached before.
    @Test
    fun `installs the cached version of a project Modrinth doesn't know and logs it as not found`() {
        val cachedJar = directory.resolve("cache/plugins/MODRINTH/example/paper/1.21/Plugin-0.9.jar")
        cachedJar.parent.createDirectories()
        cachedJar.writeText("cached")
        val modrinthWithoutProject = pluginApi { 404 to "{}" }
        val pluginsDir = directory.resolve("plugins")

        val warnings = startRecordingWarnings(PluginsLoadAction::class.java)
        val result = warnings.use {
            action(modrinthWithoutProject).execute(
                WorkflowStepConfig(),
                parameters(pluginsDir),
                context(modrinthPlugin("example")),
            )
        }

        assertTrue(result.success, result.errorMessage)
        assertEquals("cached", pluginsDir.resolve("Plugin-0.9.jar").readText())
        val notFound = "Using cached version Plugin-0.9.jar for plugin example: Modrinth has no project example"
        assertEquals(listOf(notFound), warnings.messages)
    }

    @Test
    fun `fails because the project is not found when Modrinth doesn't know it and no version is cached`() {
        val modrinthWithoutProject = pluginApi { 404 to "{}" }

        val result = action(modrinthWithoutProject).execute(
            WorkflowStepConfig(),
            parameters(),
            context(modrinthPlugin("example")),
        )

        assertFalse(result.success)
        val expected = "No cached version available for plugin example: Modrinth has no project example"
        assertEquals(expected, result.errorMessage)
    }

    // Whatever the lookup throws, the cache is tried.
    @Test
    fun `installs the cached version when the lookup throws unexpectedly`() {
        withFileServer(mapOf("/files/Plugin.jar" to "plugin")) { fileUrl ->
            val modrinthUp = pluginApi { 200 to modrinthVersions(fileUrl("/files/Plugin.jar"), "Plugin.jar", "1.2.3") }
            val brokenClient = OkHttpClient.Builder()
                .addInterceptor { _ -> throw IllegalStateException("broken client") }
                .build()
            val pluginsDir = directory.resolve("plugins")
            action(modrinthUp).execute(WorkflowStepConfig(), parameters(pluginsDir), context(modrinthPlugin("example")))
            pluginsDir.resolve("Plugin-1.2.3.jar").deleteExisting()

            val result = action(brokenClient).execute(
                WorkflowStepConfig(),
                parameters(pluginsDir),
                context(modrinthPlugin("example")),
            )

            assertTrue(result.success, result.errorMessage)
            assertEquals(listOf("Plugin-1.2.3.jar"), fileNames(pluginsDir))
        }
    }

    // The failure is logged once, as the reason the plugin is skipped.
    @Test
    fun `skips an optional plugin with nothing cached whose lookup throws, logging it once`() {
        val brokenClient = OkHttpClient.Builder()
            .addInterceptor { _ -> throw IllegalStateException("broken client") }
            .build()
        val context = context(modrinthPlugin("example", required = false))

        val warnings = startRecordingWarnings(PluginsLoadAction::class.java)
        val errors = startRecordingErrors(PluginsLoadAction::class.java)
        val result = errors.use {
            warnings.use { action(brokenClient).execute(WorkflowStepConfig(), parameters(), context) }
        }

        assertTrue(result.success, result.errorMessage)
        assertTrue(downloadedPaths(context).virtual())
        val skipped = "Skipping optional plugin example: No cached version available for plugin example: the lookup " +
            "failed: java.lang.IllegalStateException: broken client"
        assertEquals(listOf(skipped), warnings.messages)
        assertEquals(emptyList(), errors.messages)
    }

    @Test
    fun `skips an optional plugin with nothing cached whose download fails`() {
        val modrinthUp = pluginApi { 200 to modrinthVersions(UNREACHABLE_JAR_URL, "Plugin.jar", "1") }
        val context = context(modrinthPlugin("example", required = false))

        val result = action(modrinthUp).execute(WorkflowStepConfig(), parameters(), context)

        assertTrue(result.success, result.errorMessage)
        assertTrue(downloadedPaths(context).virtual())
    }

    @Test
    fun `installs the cached version when the download fails`() {
        val cachedJar = directory.resolve("cache/plugins/MODRINTH/example/paper/1.21/Plugin-0.9.jar")
        cachedJar.parent.createDirectories()
        cachedJar.writeText("cached")
        val modrinthUp = pluginApi { 200 to modrinthVersions(UNREACHABLE_JAR_URL, "Plugin.jar", "1") }
        val pluginsDir = directory.resolve("plugins")

        val result = action(modrinthUp).execute(
            WorkflowStepConfig(),
            parameters(pluginsDir),
            context(modrinthPlugin("example")),
        )

        assertTrue(result.success, result.errorMessage)
        assertEquals("cached", pluginsDir.resolve("Plugin-0.9.jar").readText())
    }

    @Test
    fun `skips an optional URL plugin whose install throws`() {
        withFileServer(mapOf("/files/Plugin.jar" to "plugin")) { fileUrl ->
            val pluginsDirInTheWay = directory.resolve("plugins")
            pluginsDirInTheWay.writeText("a file where the plugins directory belongs")
            val context = context(urlPlugin("Optional", fileUrl("/files/Plugin.jar"), required = false))

            val result = action().execute(WorkflowStepConfig(), parameters(pluginsDirInTheWay), context)

            assertTrue(result.success, result.errorMessage)
            assertTrue(downloadedPaths(context).virtual())
        }
    }

    @Test
    fun `fails for a Spigot resource ID that isn't a number, also with a cached version`() {
        val cachedJar = directory.resolve("cache/plugins/SPIGOT/essentials/paper/essentials-41.jar")
        cachedJar.parent.createDirectories()
        cachedJar.writeText("cached")
        val plugin = Plugin.newBuilder()
            .setName("Essentials")
            .setSourceType("SPIGOT")
            .setSourceValue("essentials")
            .setRequired(true)
            .build()

        val result = action().execute(WorkflowStepConfig(), parameters(), context(plugin))

        assertFalse(result.success)
        assertEquals("Invalid Spigot resource ID: essentials for plugin Essentials", result.errorMessage)
    }

    @Test
    fun `fails for a Modrinth plugin when the server software is unknown`() {
        val result = action().execute(
            WorkflowStepConfig(),
            parameters(platform = "\"\""),
            context(modrinthPlugin("example")),
        )

        assertFalse(result.success)
        val expected = "The server software is unknown, so no Modrinth version can be picked for plugin example"
        assertEquals(expected, result.errorMessage)
    }

    @Test
    fun `downloads a new Hangar version even when its file name stays the same`() {
        val files = mapOf("/files/1.0/Plugin.jar" to "first", "/files/2.0/Plugin.jar" to "second")
        withFileServer(files) { fileUrl ->
            val firstVersion =
                pluginApi { 200 to hangarVersions(fileUrl("/files/1.0/Plugin.jar"), "Plugin.jar", "1.0") }
            val secondVersion =
                pluginApi { 200 to hangarVersions(fileUrl("/files/2.0/Plugin.jar"), "Plugin.jar", "2.0") }
            val pluginsDir = directory.resolve("plugins")

            action(firstVersion).execute(WorkflowStepConfig(), parameters(pluginsDir), context(hangarPlugin("example")))
            val result = action(secondVersion).execute(
                WorkflowStepConfig(),
                parameters(pluginsDir),
                context(hangarPlugin("example")),
            )

            assertTrue(result.success, result.errorMessage)
            assertEquals("second", pluginsDir.resolve("Plugin-2.0.jar").readText())
        }
    }

    // PluginRelease refuses such a name, so the lookup is unavailable and the cached version is installed. The cache
    // folders exist, as they do once a version was cached, so a download to such a name could leave them.
    @Test
    fun `a release file name with a path from Modrinth or Hangar is never written`() {
        val modrinthCachedJar = directory.resolve("cache/plugins/MODRINTH/example/paper/1.21/Plugin-0.9.jar")
        val hangarCachedJar = directory.resolve("cache/plugins/HANGAR/example/paper/1.21/Plugin-0.9.jar")
        for (cachedJar in listOf(modrinthCachedJar, hangarCachedJar)) {
            cachedJar.parent.createDirectories()
            cachedJar.writeText("cached")
        }
        withFileServer(mapOf("/files/Plugin.jar" to "plugin")) { fileUrl ->
            val unsafeName = "../../escaped.jar"
            val modrinth = pluginApi { 200 to modrinthVersions(fileUrl("/files/Plugin.jar"), unsafeName, "1") }
            val hangar = pluginApi { 200 to hangarVersions(fileUrl("/files/Plugin.jar"), unsafeName, "1") }

            val modrinthResult =
                action(modrinth).execute(WorkflowStepConfig(), parameters(), context(modrinthPlugin("example")))
            val hangarResult =
                action(hangar).execute(WorkflowStepConfig(), parameters(), context(hangarPlugin("example")))

            assertTrue(modrinthResult.success, modrinthResult.errorMessage)
            assertTrue(hangarResult.success, hangarResult.errorMessage)
            assertEquals(emptyList(), filesWhoseNameStartsWith("escaped"))
        }
    }

    @Test
    fun `a release version with a path stays in the plugin's cache folder`() {
        withFileServer(mapOf("/files/Plugin.jar" to "plugin")) { fileUrl ->
            val versionWithPath = "../../x"
            val modrinth =
                pluginApi { 200 to modrinthVersions(fileUrl("/files/Plugin.jar"), "Plugin.jar", versionWithPath) }

            val context = context(modrinthPlugin("example"))

            val result = action(modrinth).execute(WorkflowStepConfig(), parameters(), context)

            assertTrue(result.success, result.errorMessage)
            val cached = directory.resolve("cache/plugins/MODRINTH/example/paper/1.21/Plugin-x.jar")
            val installed = directory.resolve("plugins/Plugin-x.jar")
            assertEquals(listOf(cached, installed), filesWhoseNameStartsWith("Plugin-x"))
        }
    }

    // The URL's path is decoded before its last segment is taken, so an encoded `/` can't add a directory.
    @Test
    fun `a URL plugin's file name with encoded separators stays in its cache folder`() {
        withFileServer(mapOf("/files/" to "plugin")) { fileUrl ->
            val url = fileUrl("/files/..%2F..%2Fescaped.jar")

            val result = action().execute(WorkflowStepConfig(), parameters(), context(urlPlugin("Example", url)))

            assertTrue(result.success, result.errorMessage)
            val cached = directory.resolve("cache/plugins/URL/${sha256(url)}/escaped.jar")
            val installed = directory.resolve("plugins/escaped.jar")
            assertEquals(listOf(cached, installed), filesWhoseNameStartsWith("escaped"))
        }
    }

    // Without a jar file name in the URL, the plugin's name becomes the file name, and it comes from the blueprint.
    @Test
    fun `a URL plugin without a jar name whose name isn't a plain file name is refused`() {
        withFileServer(mapOf("/download" to "plugin")) { fileUrl ->
            val url = fileUrl("/download")
            val unusableNames = listOf("../../escaped", "sub\\escaped", ".", "..", "escaped\u0000", "", " ")

            for (name in unusableNames) {
                val result = action().execute(WorkflowStepConfig(), parameters(), context(urlPlugin(name, url)))

                val expected = "The URL of plugin $name names no jar file, and the plugin name can't be used as the " +
                    "file name: it is blank, . or .., or contains /, \\ or NUL"
                assertEquals(expected, result.errorMessage)
            }
            assertEquals(emptyList(), filesWhoseNameStartsWith("escaped"))
            assertEquals(emptyList(), filesWhoseNameStartsWith(".jar"))
            assertFalse(directory.resolve("plugins").exists())
        }
    }

    // The project and the version come from the blueprint and name folders of the plugin's cache folder.
    @Test
    fun `a project or version that would lead out of the plugin cache is refused`() {
        withFileServer(mapOf("/files/Plugin.jar" to "plugin")) { fileUrl ->
            val modrinth = pluginApi { 200 to modrinthVersions(fileUrl("/files/Plugin.jar"), "Plugin.jar", "1") }
            val escapingProject = modrinthPlugin("../../../escaped-project")
            val escapingVersion = modrinthPlugin("example").toBuilder().setVersion("../../../../../escaped").build()

            val projectResult = action(modrinth).execute(WorkflowStepConfig(), parameters(), context(escapingProject))
            val versionResult = action(modrinth).execute(WorkflowStepConfig(), parameters(), context(escapingVersion))

            val projectMessage = "Plugin ../../../escaped-project can't be cached: its project, or the software or " +
                "version it is looked up for, isn't a plain folder name (../../../escaped-project/paper/1.21)"
            assertEquals(projectMessage, projectResult.errorMessage)
            assertFalse(versionResult.success)
            assertEquals(emptyList(), filesWhoseNameStartsWith("escaped"))
            assertFalse(directory.resolve("plugins").exists())
        }
    }

    // Serves [files] (path to content) on a local HTTP server; [block] gets a function that makes a path a URL.
    private fun withFileServer(files: Map<String, String>, block: ((String) -> String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        for ((path, content) in files) {
            server.createContext(path) { exchange ->
                val bytes = content.toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        try {
            block { path -> "http://127.0.0.1:${server.address.port}$path" }
        } finally {
            server.stop(0)
        }
    }

    // A client for the plugin source APIs that answers every request with [response] (status and body).
    private fun pluginApi(response: () -> Pair<Int, String>): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val (code, body) = response()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("fake")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }
        .build()

    private fun modrinthVersions(url: String, filename: String, version: String): String =
        """[{"id":"v","name":"$version","version_number":"$version","game_versions":[],"loaders":[],""" +
            """"files":[{"url":"$url","filename":"$filename","primary":true,"size":1,"hashes":{}}],""" +
            """"version_type":"release","date_published":"2024-01-01T00:00:00Z"}]"""

    private fun hangarVersions(url: String, filename: String, version: String): String =
        """{"result":[{"name":"$version","platformDependencies":{},"createdAt":"2024-01-01T00:00:00Z",""" +
            """"downloads":{"PAPER":{"downloadUrl":"$url",""" +
            """"fileInfo":{"name":"$filename","sizeBytes":1,"sha256Hash":"x"}}}}]}"""

    // The files under the test directory whose name starts with [prefix], sorted.
    private fun filesWhoseNameStartsWith(prefix: String): List<Path> = Files.walk(directory).use { paths ->
        paths.filter { path -> path.fileName.toString().startsWith(prefix) }.sorted().toList()
    }

    private fun fileNames(pluginsDir: Path): List<String> =
        pluginsDir.listDirectoryEntries().map { file -> file.fileName.toString() }.sorted()

    private fun modrinthPlugin(slug: String, required: Boolean = true): Plugin = Plugin.newBuilder()
        .setName(slug)
        .setSourceType("MODRINTH")
        .setSourceValue(slug)
        .setRequired(required)
        .build()

    private fun hangarPlugin(slug: String): Plugin = Plugin.newBuilder()
        .setName(slug)
        .setSourceType("HANGAR")
        .setSourceValue(slug)
        .setRequired(true)
        .build()

    private fun action(client: OkHttpClient = OkHttpClient()): PluginsLoadAction {
        val platformMapper = PlatformMapper(directory.resolve("platform-mappings.yml").toString())
        return PluginsLoadAction(
            downloader = testDownloader("127.0.0.1"),
            modrinth = ModrinthPluginSource(client, platformMapper),
            hangar = HangarPluginSource(client, platformMapper),
            spigot = SpigetPluginSource(client),
        )
    }

    // The node outlives the store's lock, which is fine while no other step runs.
    private fun downloadedPaths(context: WorkflowContext): ConfigurationNode =
        context.withWorkflowStore { store -> ConfigurationPaths.nodeAt(store, "plugins.downloaded-paths") }

    private fun context(vararg plugins: Plugin): WorkflowContext =
        WorkflowContext(WorkflowExecutor(emptyList()), WorkflowConfig()).also { it.set("plugins", arrayOf(*plugins)) }

    private fun parameters(
        pluginsDir: Path = directory.resolve("plugins"),
        platform: String = "paper",
    ): ConfigurationNode =
        YamlConfigurationLoader.builder().buildAndLoadString(
            """
        minecraft-version: "1.21"
        platform: $platform
        plugins-dir: "$pluginsDir"
        cache-dir: "${directory.resolve("cache")}"
        type: server
            """.trimIndent(),
        )

    private fun urlPlugin(name: String, url: String, required: Boolean = true): Plugin = Plugin.newBuilder()
        .setName(name)
        .setSourceType("URL")
        .setSourceValue(url)
        .setRequired(required)
        .build()

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        // Nothing listens on port 1, so a download from there fails.
        const val UNREACHABLE_JAR_URL = "http://127.0.0.1:1/Plugin.jar"
    }
}
