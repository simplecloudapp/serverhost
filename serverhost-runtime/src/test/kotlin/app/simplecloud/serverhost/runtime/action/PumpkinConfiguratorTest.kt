package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.configurator.ConfiguratorExecutor
import app.simplecloud.serverhost.configurator.ConfiguratorTemplates
import app.simplecloud.serverhost.configurator.RemoteConfiguratorCache
import app.simplecloud.serverhost.runtime.minecraft.ServerVersionLoader
import app.simplecloud.serverhost.runtime.minecraft.VELOCITY_SECRET_KEY
import app.simplecloud.serverhost.runtime.secrets.files.PendingSecretBindings
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.server.deployment.StartServerInformation
import app.simplecloud.serverhost.runtime.test.testDownloader
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.ServerGroupConfig
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import com.electronwill.nightconfig.core.UnmodifiableConfig
import com.electronwill.nightconfig.toml.TomlParser
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs copies of simplecloud-manifest's Pumpkin configurators (`components/serverhost-defaults/options/configurators`),
 * kept in `src/test/resources/configurators`. Nothing keeps the copies in sync with the manifest.
 */
class PumpkinConfiguratorTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `configures a standalone Pumpkin server`() {
        assertEquals(
            mapOf(
                "networking" to mapOf(
                    "query" to mapOf("address" to "0.0.0.0:25570"),
                    "java" to mapOf("address" to "0.0.0.0:25570", "max_players" to 42),
                ),
            ),
            configure("pumpkin_standalone", "unused"),
        )
    }

    @Test
    fun `configures Pumpkin behind BungeeCord`() {
        assertEquals(
            mapOf(
                "networking" to mapOf(
                    "query" to mapOf("address" to "0.0.0.0:25570"),
                    "proxy" to mapOf("enabled" to true, "bungeecord" to mapOf("enabled" to true)),
                    "java" to mapOf(
                        "address" to "0.0.0.0:25570",
                        "encryption" to false,
                        "online_mode" to false,
                        "max_players" to 42,
                    ),
                ),
            ),
            configure("pumpkin_bungeecord", "unused"),
        )
    }

    @Test
    fun `configures Pumpkin Velocity forwarding`() {
        assertEquals(
            mapOf(
                "networking" to mapOf(
                    "query" to mapOf("address" to "0.0.0.0:25570"),
                    "proxy" to mapOf(
                        "enabled" to true,
                        "velocity" to mapOf("enabled" to true, "secret" to "velocity-secret"),
                    ),
                    "java" to mapOf(
                        "address" to "0.0.0.0:25570",
                        "encryption" to false,
                        "online_mode" to false,
                        "max_players" to 42,
                    ),
                ),
            ),
            configure("pumpkin_velocity", "velocity-secret"),
        )
    }

    @Test
    fun `applies the network forwarding secret to a Pumpkin Velocity server`() {
        val configurators = Files.createDirectories(directory.resolve("configurators"))
        copyConfigurator("pumpkin_velocity", configurators)
        val downloader = testDownloader()
        val cachePath = directory.resolve("cache")
        val action = ConfiguratorAction(
            cachePath,
            ServerVersionLoader(downloader),
            ConfiguratorExecutor(
                RemoteConfiguratorCache(downloader, cachePath.resolve("configurators")),
                downloader,
                configurators,
            ),
        )
        val parameters = BasicConfigurationNode.root().also {
            it.node("configurator").set("pumpkin_velocity")
            it.node("dir").set("{{ runtime.server-dir }}")
        }
        val workflow = WorkflowConfig(
            name = "Configure Pumpkin",
            steps = listOf(
                WorkflowStepConfig(name = "configure", uses = action.getIdentifier(), with = parameters),
            ),
        )
        val runtime = BasicConfigurationNode.root().also {
            it.node("server-dir").set(directory.resolve("server").toString())
        }
        val request = StartServerRequest.newBuilder()
            .setServerGroup(
                ServerGroupConfig.newBuilder().setBaseConfig(BaseServerConfig.newBuilder().setMaxPlayers(42)),
            )
            .build()
        val configured = WorkflowExecutor(listOf(action)).executeWorkflow(workflow, runtime) {
            it.set("server-start-information", StartServerInformation(request, 25570))
            it.setContextSection(
                "secrets",
                BasicConfigurationNode.root().also { secrets ->
                    secrets.node(VELOCITY_SECRET_KEY).set("network-secret")
                },
            )
        }
        assertTrue(configured.result.success, configured.result.errorMessage)
        assertEquals(1, PendingSecretBindings.load(configured.context).size)

        val applied = ApplySecretsAction(SecretFileAccessCoordinator()).execute(
            WorkflowStepConfig(),
            BasicConfigurationNode.root().also { it.node("dir").set("{{ runtime.server-dir }}") },
            configured.context,
        )

        assertTrue(applied.success, applied.errorMessage)
        val proxy = TomlParser().parse(directory.resolve("server/pumpkin.toml").readText())
        assertEquals("network-secret", proxy.get<String>("networking.proxy.velocity.secret"))
        assertEquals(true, proxy.get<Boolean>("networking.proxy.velocity.enabled"))
    }

    private fun configure(configurator: String, forwardingSecret: String): Map<String, *> {
        val configuratorFile = copyConfigurator(configurator, directory)
        val serverDirectory = directory.resolve("server")
        val downloader = testDownloader()
        val executor = ConfiguratorExecutor(
            RemoteConfiguratorCache(downloader, directory.resolve("cache")),
            downloader,
            directory.resolve("configurators"),
        )
        val placeholders = mapOf("port" to "25570", "max-players" to "42")
        val config = executor.loadConfig(configuratorFile.readText(), placeholders, forwardingSecret)

        executor.configurate(config, serverDirectory.toFile(), replace = true, UnchangedTemplates) { null }

        return values(TomlParser().parse(serverDirectory.resolve("pumpkin.toml").readText()))
    }

    private fun copyConfigurator(name: String, target: Path): Path {
        val file = target.resolve("$name.yml")
        checkNotNull(javaClass.getResourceAsStream("/configurators/$name.yml")).use { Files.copy(it, file) }
        return file
    }

    /** Templates that keep values and paths as they are. */
    private object UnchangedTemplates : ConfiguratorTemplates {
        override fun resolveValue(value: String): String = value

        override fun resolvePath(path: String): String = path
    }

    /** The tables of [config] as nested maps, so the whole structure can be compared at once. */
    private fun values(config: UnmodifiableConfig): Map<String, *> = config.valueMap().mapValues { (_, value) ->
        when (value) {
            is UnmodifiableConfig -> values(value)
            else -> value
        }
    }
}
