package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.configurator.ConfiguratorExecutor
import app.simplecloud.serverhost.configurator.RemoteConfiguratorCache
import app.simplecloud.serverhost.runtime.minecraft.ServerVersionLoader
import app.simplecloud.serverhost.runtime.minecraft.VELOCITY_SECRET_KEY
import app.simplecloud.serverhost.runtime.secrets.files.PendingSecretBindings
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.server.deployment.StartServerInformation
import app.simplecloud.serverhost.runtime.server.deployment.port.DynamicPortRequirementAllocator
import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import app.simplecloud.serverhost.runtime.test.testDownloader
import app.simplecloud.serverhost.runtime.test.writeZip
import app.simplecloud.serverhost.shared.http.Downloader
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.BlueprintConfig
import build.buf.gen.simplecloud.controller.v2.RuntimeConfig
import build.buf.gen.simplecloud.controller.v2.RuntimeType
import build.buf.gen.simplecloud.controller.v2.ServerGroupConfig
import build.buf.gen.simplecloud.controller.v2.SourceConfig
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfiguratorActionTest {

    @TempDir
    lateinit var directory: Path

    private val definition = """
        requires:
          dynamic-ports:
            voice-chat: 24454
        paths:
          - path: "{{ runtime.port }}/config.yml"
            type: YML
            data:
              server-port: "{{ runtime.port }}"
              legacy-port: "%port%"
              voice-port: "{{ runtime.dynamic-ports.voice-chat }}"
              legacy-voice-port: "%dynamic-port-voice-chat%"
              password: "{{ secrets.PASSWORD }}"
              environment: "{{ env.PASSWORD }}"
              environment-port: "{{ env.PORT | int }}"
              forwarding: "%forwarding-secret%"
    """.trimIndent()

    @Test
    fun `inline workflow content allocates ports and defers secrets for each server`() {
        val workflow = workflow("config:\n${definition.prependIndent("  ")}")
        val originalConfig = workflow.steps.single().with.node("config").copy()
        val action = configuratorAction(directory.resolve("cache"), testDownloader())

        for (port in listOf(25565, 25566)) {
            verifyConfiguration(execute(action, workflow, port), port)
        }
        assertEquals(originalConfig, workflow.steps.single().with.node("config"))
    }

    @Test
    fun `URL workflow content is fetched once and resolved separately for each server`() {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/config.yml") { exchange ->
            requests.incrementAndGet()
            val bytes = definition.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val cachePath = directory.resolve("cache")
            val action =
                configuratorAction(
                    cachePath,
                    testDownloader("127.0.0.1"),
                )
            val workflow = workflow("configurator: \"{{ vars.configurator-url }}\"")
            workflow.variables.node("configurator-url").set("http://127.0.0.1:${server.address.port}/config.yml")

            for (port in listOf(25565, 25566)) {
                verifyConfiguration(execute(action, workflow, port), port)
            }
            assertEquals(1, requests.get())
            Files.list(cachePath.resolve("configurators")).use { files ->
                assertEquals(definition, files.toList().single().readText())
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `URL configurators on private addresses are refused unless the host is trusted`() {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/config.yml") { exchange ->
            requests.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        try {
            val action = configuratorAction(directory.resolve("cache"), testDownloader())
            val workflow = workflow("configurator: \"{{ vars.configurator-url }}\"")
            for (url in listOf("http", "https").map { "$it://127.0.0.1:${server.address.port}/config.yml" }) {
                workflow.variables.node("configurator-url").set(url)

                val result = execute(action, workflow, 25565)

                assertFalse(result.result.success, url)
            }
            assertEquals(0, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `local named configurators still run through workflows`() {
        val configurators = Files.createDirectories(directory.resolve("configurators"))
        Files.writeString(configurators.resolve("local.yml"), definition)
        val action = configuratorAction(directory.resolve("cache"), testDownloader(), configurators)

        verifyConfiguration(execute(action, workflow("configurator: local"), 25565), 25565)
    }

    @Test
    fun `a missing local configurator fails the step with one error line`() {
        val configurators = Files.createDirectories(directory.resolve("configurators"))
        val action = configuratorAction(directory.resolve("cache"), testDownloader(), configurators)

        startRecordingErrors(ConfiguratorAction::class.java).use { errors ->
            val result = execute(action, workflow("configurator: missing"), 25565)

            val expectedFile = configurators.resolve("missing.yml").toAbsolutePath().normalize()
            val expectedMessage = "Configurator not found: missing (looked for $expectedFile)"
            assertEquals("Step '1. configure' failed: $expectedMessage", result.result.errorMessage)
            assertEquals(listOf(expectedMessage), errors.messages)
            assertEquals(emptyList(), errors.exceptions)
        }
    }

    @Test
    fun `rejects ambiguous missing and malformed sources before writing files`() {
        val action = configuratorAction(directory.resolve("cache"), testDownloader())
        val context = WorkflowContext(WorkflowExecutor(emptyList()), WorkflowConfig())
        for (source in listOf(
            "dir: unused",
            "configurator: paper\nconfig:\n  paths: []",
            "configurator: ''",
            "configurator: [paper]",
            "config: plain text",
            "config: []",
        )) {
            val parameters = YamlConfigurationLoader.builder().buildAndLoadString(source)
            val result = action.execute(WorkflowStepConfig(), parameters, context)
            assertFalse(result.success, source)
            assertFalse(result.errorMessage.orEmpty().contains("Missing required context"), result.errorMessage)
        }
        Files.list(directory).use { assertEquals(0, it.count()) }
    }

    @Test
    fun `inline requirements fail clearly when ports cannot be allocated`() {
        val action = configuratorAction(directory.resolve("cache"), testDownloader())

        val result =
            execute(action, workflow("config:\n${definition.prependIndent("  ")}"), 25565, allocatePorts = false)

        assertFalse(result.result.success)
        assertTrue(result.result.errorMessage.orEmpty().contains("outside server preparation: voice-chat"))
        assertFalse(Files.exists(directory.resolve("server-25565/25565/config.yml")))
    }

    @Test
    fun `inline content rejects missing secrets and secret expressions in destination paths`() {
        val action = configuratorAction(directory.resolve("cache"), testDownloader())
        for (content in listOf(
            definition.replace("secrets.PASSWORD", "secrets.MISSING"),
            definition.replace("env.PASSWORD", "env.MISSING"),
            definition.replace("{{ runtime.port }}/config.yml", "{{ secrets.PASSWORD }}/config.yml"),
        )) {
            val result = execute(action, workflow("config:\n${content.prependIndent("  ")}"), 25565)

            assertFalse(result.result.success)
            assertTrue(
                result.result.errorMessage.orEmpty().contains("Missing values") ||
                    result.result.errorMessage.orEmpty().contains("not supported"),
            )
            assertTrue(PendingSecretBindings.load(result.context).isEmpty())
            assertFalse(Files.exists(directory.resolve("server-25565/25565/config.yml")))
        }
    }

    @Test
    fun `a failing operation fails the action without recording secret bindings`() {
        val action = configuratorAction(directory.resolve("cache"), testDownloader())
        // A TXT operation whose data is not a string can't be loaded, after the YML operation was written.
        val content = definition + "\n" +
            """
              - path: "message.txt"
                type: TXT
                data:
                  not: text
            """.trimIndent().prependIndent("  ")

        val result = execute(action, workflow("config:\n${content.prependIndent("  ")}"), 25565)

        assertFalse(result.result.success)
        val expectedMessage = "Step '1. configure' failed: " +
            "Configurator operation 2 (TXT file 'message.txt'): The data of a TXT file must be text"
        assertEquals(expectedMessage, result.result.errorMessage)
        assertTrue(PendingSecretBindings.load(result.context).isEmpty())
        assertTrue(Files.exists(directory.resolve("server-25565/25565/config.yml")))
        assertFalse(Files.exists(directory.resolve("server-25565/message.txt")))
    }

    @Test
    fun `defaults come from the URL when the server is an archive without a jar`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/defaults.yml") { exchange ->
            val bytes = "motd: default".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val archive = writeZip(directory.resolve("server.jar.zip"), "server.jar" to "launcher")
            val runtime = RuntimeConfig.newBuilder().setType(RuntimeType.RUNTIME_TYPE_JAVA)
            val blueprint = BlueprintConfig.newBuilder().setServerUrl(archive.toString()).setRuntime(runtime).build()
            val content = """
                paths:
                  - path: "config.yml"
                    type: YML
                    defaults:
                      jar-entry: "defaults.yml"
                      url: "http://127.0.0.1:${server.address.port}/defaults.yml"
                    data:
                      port: 1
            """.trimIndent()
            val action = configuratorAction(directory.resolve("cache"), testDownloader("127.0.0.1"))

            val result = execute(
                action,
                workflow("config:\n${content.prependIndent("  ")}"),
                25565,
                blueprint = blueprint,
            )

            assertTrue(result.result.success, result.result.errorMessage)
            assertTrue("motd: default" in directory.resolve("server-25565/config.yml").readText())
        } finally {
            server.stop(0)
        }
    }

    private fun configuratorAction(
        cachePath: Path,
        downloader: Downloader,
        configuratorsDirectory: Path = directory.resolve("configurators"),
    ): ConfiguratorAction {
        return ConfiguratorAction(
            cachePath,
            ServerVersionLoader(downloader),
            ConfiguratorExecutor(
                RemoteConfiguratorCache(downloader, cachePath.resolve("configurators")),
                downloader,
                configuratorsDirectory,
            ),
        )
    }

    private fun workflow(source: String): WorkflowConfig {
        return requireNotNull(
            YamlConfigurationLoader.builder().buildAndLoadString(
                """
            name: Configure server
            steps:
              - name: configure
                uses: simplecloud/configurate
                with:
                  dir: "{{ runtime.server-dir }}"
                """.trimIndent() + "\n" + source.prependIndent("      "),
            ).get(WorkflowConfig::class.java),
        )
    }

    private fun execute(
        action: ConfiguratorAction,
        workflow: WorkflowConfig,
        port: Int,
        allocatePorts: Boolean = true,
        blueprint: BlueprintConfig = BlueprintConfig.getDefaultInstance(),
    ): WorkflowExecutionResult {
        val baseConfig = BaseServerConfig.newBuilder()
            .setName("Lobby")
            .setSourceConfig(SourceConfig.newBuilder().setBlueprint(blueprint))
        val request = StartServerRequest.newBuilder()
            .setNumericalId(port)
            .setServerGroup(ServerGroupConfig.newBuilder().setBaseConfig(baseConfig))
            .build()
        val information = StartServerInformation(request, port)
        val runtime = BasicConfigurationNode.root()
        runtime.node("port").set(port)
        runtime.node("server-dir").set(directory.resolve("server-$port").toString())
        return WorkflowExecutor(listOf(action)).executeWorkflow(workflow, runtime) { context ->
            context.set("server-start-information", information)
            val secrets = BasicConfigurationNode.root()
            secrets.node("PASSWORD").set("password-$port")
            secrets.node(VELOCITY_SECRET_KEY).set("forwarding-$port")
            context.setContextSection("secrets", secrets)
            val environment = BasicConfigurationNode.root()
            environment.node("PASSWORD").set("environment-$port")
            environment.node("PORT").set(port.toString())
            context.setContextSection("env", environment)
            when {
                allocatePorts -> context.set(
                    DynamicPortRequirementAllocator.WORKFLOW_CONTEXT_KEY,
                    DynamicPortRequirementAllocator { requirements ->
                        assertEquals(mapOf("voice-chat" to 24454), requirements)
                        information.addDynamicPort("voice-chat", port + 100)
                        information.dynamicPorts
                    },
                )
            }
        }
    }

    private fun verifyConfiguration(result: WorkflowExecutionResult, port: Int) {
        assertTrue(result.result.success, result.result.errorMessage)
        val file = directory.resolve("server-$port/$port/config.yml")
        val written = YamlConfigurationLoader.builder().path(file).build().load()
        assertEquals(port.toString(), written.node("server-port").string)
        assertEquals(port.toString(), written.node("legacy-port").string)
        assertEquals((port + 100).toString(), written.node("voice-port").string)
        assertEquals((port + 100).toString(), written.node("legacy-voice-port").string)
        assertEquals("{{ secrets.PASSWORD }}", written.node("password").string)
        assertEquals("{{ secrets.$VELOCITY_SECRET_KEY }}", written.node("forwarding").string)
        assertEquals("{{ env.PASSWORD }}", written.node("environment").string)
        assertEquals("{{ env.PORT | int }}", written.node("environment-port").string)
        assertEquals(4, PendingSecretBindings.load(result.context).size)

        val parameters = BasicConfigurationNode.root()
        parameters.node("dir").set("{{ runtime.server-dir }}")
        val applySecrets = ApplySecretsAction(
            SecretFileAccessCoordinator(),
        ).execute(WorkflowStepConfig(), parameters, result.context)
        assertTrue(applySecrets.success, applySecrets.errorMessage)
        val materialized = YamlConfigurationLoader.builder().path(file).build().load()
        assertEquals("password-$port", materialized.node("password").string)
        assertEquals("environment-$port", materialized.node("environment").string)
        assertEquals(port, materialized.node("environment-port").raw())
        assertEquals("forwarding-$port", materialized.node("forwarding").string)
    }
}
