package app.simplecloud.serverhost.runtime.server.deployment.port

import app.simplecloud.serverhost.runtime.action.buildConfiguratorPlaceholders
import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.Program
import app.simplecloud.serverhost.runtime.process.docker.DockerRunCommand
import app.simplecloud.serverhost.runtime.server.deployment.RuntimeArgumentResolver
import app.simplecloud.serverhost.runtime.server.deployment.StartServerInformation
import app.simplecloud.serverhost.runtime.server.toConfigurationNode
import app.simplecloud.serverhost.runtime.test.testLaunchSpecBuilder
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.ServerGroupConfig
import build.buf.gen.simplecloud.controller.v2.ServerType
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ServerPortAllocatorTest {

    private val portFinder = PortFinder()
    private val allocator = ServerPortAllocator(defaultPortRange = DEFAULT_RANGE, portFinder, OWNER)

    @AfterTest
    fun releasePorts() {
        portFinder.releasePorts(VALID_PORTS.toList(), OWNER)
        portFinder.releasePorts(VALID_PORTS.toList(), OTHER_SERVER)
    }

    @Test
    fun `allocates named dynamic ports from their configured starting ports`() {
        val information = allocator.allocate(
            request(
                "start-port" to "41000",
                "dynamic-port:voicechat" to "42000",
                "dynamic-port:query" to "41000",
            ),
        )

        val primaryPort = information.port
        val voicechatPort = information.dynamicPorts.getValue("voicechat")
        val queryPort = information.dynamicPorts.getValue("query")
        assertTrue(primaryPort in 41_000..41_100, "primary port $primaryPort")
        assertTrue(voicechatPort in 42_000..42_100, "voicechat port $voicechatPort")
        assertTrue(queryPort in 41_000..41_100 && queryPort != primaryPort, "query port $queryPort")
        assertEquals(setOf(primaryPort, voicechatPort, queryPort), information.allocatedPorts)
        assertEquals(information.allocatedPorts, findOwnedPorts(information.allocatedPorts))
    }

    @Test
    fun `releases the primary port when a declaration is invalid`() {
        assertFailsWith<IllegalArgumentException> {
            allocator.allocate(request("dynamic-port:Voice Chat" to "24454"))
        }

        assertEquals(emptySet(), findOwnedPorts(DEFAULT_RANGE.toList()))
    }

    @Test
    fun `releases the primary and earlier dynamic ports when a later declaration fails`() {
        assertFailsWith<IllegalArgumentException> {
            allocator.allocate(
                request(
                    "dynamic-port:alpha" to "42000",
                    "dynamic-port:beta" to "43000",
                    "dynamic-port:gamma" to "not-a-port",
                ),
            )
        }

        val searchedPorts = DEFAULT_RANGE + (42_000..42_100) + (43_000..43_100)
        assertEquals(emptySet(), findOwnedPorts(searchedPorts))
    }

    @Test
    fun `uses the start port property before the default range`() {
        val declaredPort = allocator.allocate(request("start-port" to "43000")).port
        val defaultPort = allocator.allocate(request()).port

        assertTrue(declaredPort in 43_000..43_100, "declared start port gave $declaredPort")
        assertTrue(defaultPort in DEFAULT_RANGE, "default range gave $defaultPort")
    }

    @Test
    fun `rolls back configurator requirements allocated before a failing one`() {
        val information = StartServerInformation(
            startServerRequest = request("dynamic-port:query" to "25565"),
            port = 25_565,
            dynamicPorts = mapOf("query" to 25_566),
        )

        assertFailsWith<IllegalArgumentException> {
            allocator.allocateRequiredDynamicPorts(
                information,
                mapOf("alpha" to 42_000, "beta" to 42_200, "gamma_invalid" to 42_400, "query" to 25_000),
            )
        }

        assertEquals(emptySet(), findOwnedPorts((42_000..42_300).toList()))
        assertEquals(mapOf("query" to 25_566), information.dynamicPorts)
    }

    @Test
    fun `allocates configurator requirements and preserves explicitly declared ports`() {
        portFinder.reservePorts(listOf(42_454), OTHER_SERVER)
        val information = StartServerInformation(
            startServerRequest = request("dynamic-port:query" to "25565"),
            port = 25_565,
            dynamicPorts = mapOf("query" to 25_566),
        )

        val allocated = allocator.allocateRequiredDynamicPorts(
            information,
            mapOf("query" to 25_000, "simple-voice-chat" to 42_454),
        )

        val voiceChatPort = allocated.getValue("simple-voice-chat")
        assertEquals(25_566, allocated.getValue("query"))
        assertTrue(voiceChatPort in 42_455..42_554, "simple-voice-chat port $voiceChatPort")
        assertEquals(allocated, information.dynamicPorts)
    }

    // The ports among [ports] that a server owns; the probe that finds out releases its own reservations again.
    private fun findOwnedPorts(ports: Collection<Int>): Set<Int> {
        val ownedByServers = portFinder.reservePorts(ports, PROBE)
        portFinder.releasePorts(ports, PROBE)
        return ownedByServers
    }

    @Test
    fun `exposes selected ports in deployment information and placeholders`() {
        val request = request(
            "dynamic-port:voicechat" to "24454",
            "region" to "eu-central",
        )
        val information = StartServerInformation(
            startServerRequest = request,
            port = 25_565,
            dynamicPorts = mapOf("voicechat" to 24_454),
        )

        val deploymentInformation = information.toConfigurationNode(Path.of("cache"))
        val placeholders = buildConfiguratorPlaceholders(information)

        assertEquals(24_454, deploymentInformation.node("dynamic-ports", "voicechat").int)
        assertEquals(24_454, deploymentInformation.node("properties", "dynamic-port-voicechat").int)
        assertEquals(true, deploymentInformation.node("properties", "dynamic-port:voicechat").virtual())
        assertEquals("24454", placeholders["dynamic-port-voicechat"])
        assertEquals("server-1", deploymentInformation.node("server-id").string)
        assertEquals("Lobby-7", deploymentInformation.node("nice-id").string)
        assertEquals(
            mapOf("region" to "eu-central", "dynamic-port-voicechat" to "24454"),
            information.resolvedProperties,
        )
    }

    @Test
    fun `resolves deployment placeholders in json and plain runtime arguments`() {
        val information = StartServerInformation(
            startServerRequest = request("region" to "eu-central"),
            port = 25_565,
            dynamicPorts = mapOf("voicechat" to 24_454),
        )
        val deploymentInformation = information.toConfigurationNode(Path.of("cache")).also {
            it.node("server-dir").set("C:\\Simple Cloud\\Lobby-7")
        }

        val jsonArguments = RuntimeArgumentResolver.resolve(
            """["-Dserver={{ runtime.server-id }}","-Dvoice={{ runtime.dynamic-ports.voicechat }}","--region={{ runtime.properties.region }}","-Ddir={{ runtime.server-dir }}"]""",
            deploymentInformation,
        )
        val plainArguments = RuntimeArgumentResolver.resolve(
            "--port {{ runtime.port }}",
            deploymentInformation,
        )

        assertEquals(
            listOf(
                "-Dserver=server-1",
                "-Dvoice=24454",
                "--region=eu-central",
                "-Ddir=C:\\Simple Cloud\\Lobby-7",
            ),
            jsonArguments,
        )
        assertEquals(listOf("--port", "25565"), plainArguments)

        val plainPathArgument = RuntimeArgumentResolver.resolve(
            "--dir={{ runtime.server-dir }}",
            deploymentInformation,
        )
        assertEquals(listOf("--dir=C:\\Simple Cloud\\Lobby-7"), plainPathArgument)

        val defaultPortArgument = RuntimeArgumentResolver.resolve(
            "--query-port={{ runtime.dynamic-ports.query || 24454 }}",
            deploymentInformation,
        )
        assertEquals(listOf("--query-port=24454"), defaultPortArgument)
    }

    @Test
    fun `publishes named ports for tcp and udp in docker`() {
        val information = StartServerInformation(
            startServerRequest = request(),
            port = 25_565,
            dynamicPorts = mapOf("voicechat" to 24_454, "query" to 25_566),
        )

        assertEquals(
            listOf(
                "25565:25565",
                "24454:24454/tcp",
                "24454:24454/udp",
                "25566:25566/tcp",
                "25566:25566/udp",
            ),
            dockerPortMappings(information),
        )
    }

    // The `-p` values of the `docker run` command for the information's published ports.
    private fun dockerPortMappings(information: StartServerInformation): List<String> {
        val ports = testLaunchSpecBuilder(Path.of("cache")).listPublishedPorts(information)
        val spec = LaunchSpec("lobby-7", Program(listOf("true")), Path.of("/srv"), ports = ports)
        val cidFile = Path.of("/tmp/run/container-id")
        val dockerRunCommand = DockerRunCommand.build(spec, image = "image", cidFile = cidFile, user = null)
        val optionsWithValues = dockerRunCommand.zipWithNext()
        val portOptions = optionsWithValues.filter { (option, _) -> option == "-p" }
        return portOptions.map { (_, mapping) -> mapping }
    }

    private fun request(vararg properties: Pair<String, String>): StartServerRequest {
        val baseConfig = BaseServerConfig.newBuilder()
            .setName("Lobby")
            .setType(ServerType.SERVER_TYPE_SERVER)
            .putAllProperties(properties.toMap())
            .build()

        return StartServerRequest.newBuilder()
            .setServerId("server-1")
            .setNumericalId(7)
            .setServerGroup(
                ServerGroupConfig.newBuilder()
                    .setBaseConfig(baseConfig)
                    .build(),
            )
            .build()
    }

    private companion object {
        const val OWNER = "server-1"
        const val OTHER_SERVER = "server-2"
        const val PROBE = "probe"
        val DEFAULT_RANGE = 41_000..41_100
    }
}
