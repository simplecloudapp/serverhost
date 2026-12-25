package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.MemoryLimits
import app.simplecloud.serverhost.runtime.process.Platform
import app.simplecloud.serverhost.runtime.process.ProcessRecord
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.process.Program
import app.simplecloud.serverhost.runtime.process.PublishedPort
import app.simplecloud.serverhost.runtime.process.Runtime
import app.simplecloud.serverhost.runtime.process.docker.DockerHost
import app.simplecloud.serverhost.runtime.process.docker.DockerRunCommand
import app.simplecloud.serverhost.runtime.process.docker.FakeDocker
import app.simplecloud.serverhost.runtime.process.readProcessRecord
import app.simplecloud.serverhost.runtime.process.terminal.FakeTerminalMultiplexer
import app.simplecloud.serverhost.runtime.process.terminal.TerminalHost
import app.simplecloud.serverhost.runtime.process.writeProcessRecord
import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.deployment.port.PortFinder
import app.simplecloud.serverhost.runtime.server.deployment.wrapper.ServerStartWrapper
import app.simplecloud.serverhost.runtime.test.RecordingNatsSender
import app.simplecloud.serverhost.runtime.test.startWrapperBuilt
import app.simplecloud.serverhost.runtime.test.testDeploymentContext
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.BlueprintConfig
import build.buf.gen.simplecloud.controller.v2.InternalServerStartingEvent
import build.buf.gen.simplecloud.controller.v2.InternalServerStoppedEvent
import build.buf.gen.simplecloud.controller.v2.RuntimeConfig
import build.buf.gen.simplecloud.controller.v2.RuntimeType
import build.buf.gen.simplecloud.controller.v2.ServerGroupConfig
import build.buf.gen.simplecloud.controller.v2.ServerType
import build.buf.gen.simplecloud.controller.v2.SourceConfig
import build.buf.gen.simplecloud.controller.v2.SourceType
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the observable behaviour of server deployments — command lines, environment, NATS events, cache entries and
 * recovery — which the controller, the start wrapper, workflows and older serverhosts depend on. Both hosts run the same
 * start wrapper command in the server directory.
 */
class DeploymentBehaviourTest {

    private val tempDir = Files.createTempDirectory("DeploymentBehaviourTest")
    private val cacheRoot = Files.createTempDirectory(tempDir, "deployment-behaviour")
    private val nats = RecordingNatsSender()
    private val findJava = { _: String -> "/opt/java/21/bin/java" }
    private val portFinder = PortFinder()
    private val missingContainerDocker = FakeDocker(
        Files.createTempDirectory(cacheRoot, "docker"),
        mapOf("inspect" to FakeDocker.Answer(1, "Error: No such object: ${FakeDocker.CONTAINER_ID}")),
    )
    private val context = testDeploymentContext(cacheRoot, nats, portFinder = portFinder)
    private val startWrapper = context.launchTools.startWrapper
    private val launchSpecBuilder = context.launchTools.launchSpecBuilder

    @AfterTest
    fun deleteTempDir() {
        tempDir.toFile().deleteRecursively()
    }

    // Every server runs under the start wrapper, so placing its files needs the wrapper binaries (built with Go).
    @Test
    fun `java server program, the same for every host`() {
        requireStartWrapper()
        val jar = Files.createTempFile(cacheRoot, "paper", ".jar")
        val directory = Files.createDirectories(cacheRoot.resolve("running/Lobby/Lobby-7"))
        val information = StartServerInformation(request(jar), port = 25565, dynamicPorts = mapOf("voicechat" to 24454))

        val start = prepareStart(information, directory, Platform.detectCurrent())

        // `$SERVER_MOTD` stays in the argv; the shell expands it.
        assertEquals(Program(listOf("/bin/sh", "-c", javaPayload(jar)), Runtime.Java("21")), start.spec.program)
        assertEquals(directory, start.spec.workingDirectory)
        assertEquals(EXPECTED_ENVIRONMENT, start.spec.environment.toList())
        assertEquals(
            listOf(
                PublishedPort(25565),
                PublishedPort(24454, setOf(PublishedPort.Protocol.TCP, PublishedPort.Protocol.UDP)),
            ),
            start.spec.ports,
        )
        assertEquals(MemoryLimits(limitMegabytes = 1638, reservationMegabytes = 716), start.spec.memoryLimits)
        assertEquals(listOf(jar.fileName.toString(), "start-wrapper"), start.placedFiles)
        assertTrue(Files.isSameFile(jar, directory.resolve(jar.fileName)))
        assertTrue(Files.isExecutable(directory.resolve("start-wrapper")))
    }

    @Test
    fun `docker java server`() {
        requireStartWrapper()
        val jar = Files.createTempFile(cacheRoot, "paper", ".jar")
        val directory = Files.createDirectories(cacheRoot.resolve("running/Lobby/Lobby-7"))
        val information = StartServerInformation(request(jar), port = 25565, dynamicPorts = mapOf("voicechat" to 24454))

        val start = prepareStart(information, directory, DockerHost().platform)
        val image = DockerRunCommand.selectImage(start.spec.program.runtime)

        assertEquals(
            listOf("run", "-d", "--name", "simplecloud-Lobby-7", "--cidfile", "/tmp/run/container-id") +
                listOf("-p", "25565:25565", "-p", "24454:24454/tcp", "-p", "24454:24454/udp") +
                listOf("-v", "$directory:/server", "-e", "HOME=/server") +
                EXPECTED_ENVIRONMENT.flatMap { (key, value) -> listOf("-e", "$key=$value") } +
                listOf("--memory=1638m", "--memory-reservation=716m", "-w", "/server", "eclipse-temurin:21-jdk") +
                listOf("/bin/sh", "-c", javaPayload(jar)),
            DockerRunCommand.build(start.spec, image, Path.of("/tmp/run/container-id"), user = null),
        )
    }

    @Test
    fun `screen or tmux java server`() {
        requireStartWrapper()
        val jar = Files.createTempFile(cacheRoot, "paper", ".jar")
        val directory = Files.createDirectories(cacheRoot.resolve("running/Lobby/Lobby-7"))
        val information = StartServerInformation(request(jar), port = 25565, dynamicPorts = mapOf("voicechat" to 24454))
        val jdk = fakeJdk()
        val sessionProcess = ProcessBuilder("sleep", "30").start()
        try {
            val multiplexer = FakeTerminalMultiplexer(pid = sessionProcess.pid(), runsCommands = false)
            val host = TerminalHost(multiplexer, { jdk.resolve("bin/java").toString() }, serverhostPath = "/usr/bin")
            val start = prepareStart(information, directory, host.platform)

            host.start(start.spec)

            val session = multiplexer.startedSessions.single()
            assertEquals("exec '/bin/sh' '-c' '${javaPayload(jar)}'", session.command)
            assertEquals(
                EXPECTED_ENVIRONMENT + listOf("PATH" to "$jdk/bin:/usr/bin", "JAVA_HOME" to jdk.toString()),
                session.environment.toList(),
            )
        } finally {
            sessionProcess.destroyForcibly()
        }
    }

    @Test
    fun `binary server program, the same for every host`() {
        requireStartWrapper()
        val binary = Files.createTempFile(cacheRoot, "pumpkin", "")
        val directory = Files.createDirectories(cacheRoot.resolve("running/Lobby/Lobby-7"))
        val information = StartServerInformation(binaryRequest(binary), port = 25565)

        val start = prepareStart(information, directory, DockerHost().platform)
        val image = DockerRunCommand.selectImage(start.spec.program.runtime)

        val payload =
            "exec ./start-wrapper --command \"./server-binary --log-level debug --port 25565\"" + WRAPPER_FLAGS
        assertEquals(Program(listOf("/bin/sh", "-c", payload)), start.spec.program)
        assertEquals(
            listOf("--memory=1638m", "--memory-reservation=716m", "-w", "/server", "buildpack-deps:noble-curl") +
                listOf("/bin/sh", "-c", payload),
            DockerRunCommand.build(start.spec, image, Path.of("/tmp/run/container-id"), user = null).takeLast(8),
        )
        assertEquals(listOf("server-binary", "start-wrapper"), start.placedFiles)
        assertFalse(Files.isSameFile(binary, directory.resolve("server-binary")))
        assertTrue(Files.isExecutable(directory.resolve("server-binary")))
    }

    @Test
    fun `screen or tmux binary server`() {
        requireStartWrapper()
        val binary = Files.createTempFile(cacheRoot, "pumpkin", "")
        val directory = Files.createDirectories(cacheRoot.resolve("running/Lobby/Lobby-7"))
        val information = StartServerInformation(binaryRequest(binary), port = 25565)
        val sessionProcess = ProcessBuilder("sleep", "30").start()
        try {
            val multiplexer = FakeTerminalMultiplexer(pid = sessionProcess.pid(), runsCommands = false)
            val host = TerminalHost(multiplexer, findJava)
            val start = prepareStart(information, directory, host.platform)

            host.start(start.spec)

            val session = multiplexer.startedSessions.single()
            assertEquals(
                "exec '/bin/sh' '-c' 'exec ./start-wrapper --command \"./server-binary --log-level debug" +
                    " --port 25565\"$WRAPPER_FLAGS'",
                session.command,
            )
            assertEquals(launchSpecBuilder.buildEnvironment(information), session.environment)
        } finally {
            sessionProcess.destroyForcibly()
        }
    }

    @Test
    fun `start wrapper command escapes backslashes and quotes in every value`() {
        assertEquals(
            "./start-wrapper --command \"java -jar \\\"my server.jar\\\" C:\\\\x\"" +
                " --server-id \"se\\\"rv\\\\er\"",
            startWrapper.buildCommandLine(
                "java -jar \"my server.jar\" C:\\x",
                listOf("--server-id" to "se\"rv\\er"),
            ),
        )
    }

    // Every local user can read a process's command line; the wrapper reads the secret from its environment.
    @Test
    fun `the network secret is only in the environment, not on the command line`() {
        val information = StartServerInformation(request(), port = 25565)
        val directory = Files.createTempDirectory(cacheRoot, "secret")
        val serverFile = CachedServerFile.Binary(directory.resolve("server"))

        val spec = launchSpecBuilder.buildLaunchSpec(
            "Lobby-7",
            information,
            directory,
            serverFile,
            deploymentInformation(),
        )

        assertTrue(spec.program.command.none { argument -> "test-secret" in argument }, spec.program.command.toString())
        assertEquals("test-secret", spec.environment["SIMPLECLOUD_NETWORK_SECRET"])
    }

    // A stand-in wrapper prints what it receives: the shell expands `$VARIABLES` and passes everything else on.
    @Test
    fun `the start wrapper receives the server command with variables expanded`() {
        val directory = Files.createTempDirectory(cacheRoot, "wrapper-shell")
        val wrapper = directory.resolve("start-wrapper")
        Files.writeString(wrapper, "#!/bin/sh\nprintf '%s\\n' \"\$@\" > arguments.txt\n")
        wrapper.toFile().setExecutable(true)
        val server = Program(listOf("java", "-jar", "my\"server\".jar", "C:\\x", "\$SERVER_MOTD", "'quoted'"))
        val program = startWrapper.wrap(server, StartServerInformation(request(), port = 25565))

        val process = ProcessBuilder(program.command).directory(directory.toFile())
        process.environment()["SERVER_MOTD"] = "hello world"
        assertEquals(0, process.start().waitFor())

        assertEquals(
            listOf("--command", "java -jar my\"server\".jar C:\\x hello world 'quoted'") +
                wrapperFlags().flatMap { (flag, value) -> listOf(flag, value) },
            Files.readAllLines(directory.resolve("arguments.txt")),
        )
    }

    @Test
    fun `server environment`() {
        val information = StartServerInformation(request(), port = 25565, dynamicPorts = mapOf("voicechat" to 24454))

        assertEquals(EXPECTED_ENVIRONMENT, launchSpecBuilder.buildEnvironment(information).toList())
    }

    @Test
    fun `server environment for a network without a display name`() {
        val request = request().toBuilder().clearNetworkDisplayName().build()
        val information = StartServerInformation(request, port = 25565, dynamicPorts = mapOf("voicechat" to 24454))

        val environment = launchSpecBuilder.buildEnvironment(information)

        assertEquals(EXPECTED_ENVIRONMENT.toMap() - "SIMPLECLOUD_NETWORK_DISPLAY_NAME", environment)
    }

    @Test
    fun `server environment from a controller that sends no network display name or slug`() {
        val request = request().toBuilder().clearNetworkDisplayName().clearNetworkSlug().build()
        val information = StartServerInformation(request, port = 25565, dynamicPorts = mapOf("voicechat" to 24454))

        val environment = launchSpecBuilder.buildEnvironment(information)

        assertEquals(
            EXPECTED_ENVIRONMENT.toMap() - "SIMPLECLOUD_NETWORK_DISPLAY_NAME" - "SIMPLECLOUD_NETWORK_SLUG",
            environment,
        )
    }

    @Test
    fun `server variables leave out the NATS and controller URLs and the network credentials`() {
        val information = StartServerInformation(request(), port = 25565, dynamicPorts = mapOf("voicechat" to 24454))

        val variables = buildServerVariables(information)

        val leftOut = setOf(
            "SIMPLECLOUD_NATS_URL",
            "SIMPLECLOUD_CONTROLLER_URL",
            "SIMPLECLOUD_NETWORK_ID",
            "SIMPLECLOUD_NETWORK_SECRET",
        )
        assertEquals(EXPECTED_ENVIRONMENT.toMap() - leftOut, variables)
    }

    @Test
    fun `starting event`() {
        context.events.publishStarting("server-1", 25565)

        val (topic, payload) = nats.published.single()
        assertEquals("test-network.server.server-1.starting", topic)
        val event = InternalServerStartingEvent.parseFrom(payload)
        assertEquals("server-1", event.serverId)
        assertEquals("10.0.0.5", event.ip)
        assertEquals(25565, event.port)
    }

    @Test
    fun `cache entry after a local start`() {
        val entry = BasicConfigurationNode.root()

        val record = ProcessRecord(
            "Lobby-7",
            DeploymentType.LOCAL,
            ProcessRef("4242", 1_700_000_000_000),
            Path.of("/srv/lobby-7"),
        )

        entry.writeProcessRecord(record)

        assertEquals("Lobby-7", entry.node("nice-id").string)
        assertEquals("LOCAL", entry.node("deployment-type").string)
        assertEquals("/srv/lobby-7", entry.node("server-dir").string)
        assertEquals(4242, entry.node("process-id").long)
        assertEquals(1_700_000_000_000, entry.node("start-time").long)
        assertTrue(entry.node("deployed").boolean)
        assertEquals(record, entry.readProcessRecord(DeploymentType.DOCKER))
    }

    @Test
    fun `cache entry after a docker start`() {
        val entry = BasicConfigurationNode.root()

        val record = ProcessRecord(
            "Lobby-7",
            DeploymentType.DOCKER,
            ProcessRef("container-abc", 1_700_000_000_000),
            Path.of("/srv/lobby-7"),
        )

        entry.writeProcessRecord(record)

        assertEquals("DOCKER", entry.node("deployment-type").string)
        assertEquals("container-abc", entry.node("container-id").string)
        assertEquals(1_700_000_000_000, entry.node("start-time").long)
        assertTrue(entry.node("deployed").boolean)
        assertEquals(record, entry.readProcessRecord(DeploymentType.LOCAL))
    }

    @Test
    fun `local recovery of an exited process cleans up`() {
        val deadProcess = ProcessBuilder("true").start()
        deadProcess.waitFor()
        val deadPid = deadProcess.pid()
        val entry = recoveryEntry().apply {
            node("process-id").set(deadPid)
            node("start-time").set(1L)
        }
        DeploymentInformationCache(cacheRoot).save("server-1", entry)
        val deployment = recoverDeployment(DeploymentType.LOCAL)
        deployment.onExit().get(5, TimeUnit.SECONDS)

        assertRecoveredAndCleanedUp(deployment.serverDirectory)
    }

    // Docker reports a container that doesn't exist as missing, so it isn't running.
    @Test
    fun `docker recovery of a stopped container cleans up`() {
        val entry = recoveryEntry().apply {
            node("container-id").set(FakeDocker.CONTAINER_ID)
            node("start-time").set(1L)
        }
        DeploymentInformationCache(cacheRoot).save("server-1", entry)
        val deployment = recoverDeployment(DeploymentType.DOCKER)
        deployment.onExit().get(10, TimeUnit.SECONDS)

        assertRecoveredAndCleanedUp(deployment.serverDirectory)
    }

    @Test
    fun `local recovery takes over a running process from an old cache entry`() {
        val process = ProcessBuilder("sleep", "30").start()
        try {
            val ports = freePorts(2)
            DeploymentInformationCache(cacheRoot).save("server-1", oldLocalCacheEntry(process.toHandle(), ports))
            val deployments = deployments()

            deployments.recoverAll()

            val deployment = deployments.listAll().single()
            assertEquals("Lobby-7", deployment.niceId)
            assertFalse(deployment.onExit().isDone)
            assertTrue(nats.published.isEmpty())

            process.destroy()
            nats.awaitTopic("test-network.server.server-1.cleanup-complete")
            assertTrue(deployments.listAll().isEmpty())
            ports.forEach { port -> assertEquals(port, portFinder.findAvailablePort(port..port, "test")) }
            portFinder.releasePorts(ports, "test")
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `local recovery leaves a process with another start time alone`() {
        val process = ProcessBuilder("sleep", "30").start()
        try {
            val entry = oldLocalCacheEntry(process.toHandle(), freePorts(2))
            entry.node("start-time").set(entry.node("start-time").long + 1)
            DeploymentInformationCache(cacheRoot).save("server-1", entry)
            val deployments = deployments()

            deployments.recoverAll()
            nats.awaitTopic("test-network.server.server-1.cleanup-complete")

            assertTrue(deployments.listAll().isEmpty())
            assertTrue(process.isAlive)
            assertFalse(cacheRoot.resolve("deployment/server-1.yml").exists())
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `a process record requires the process keys`() {
        assertFailsWith<IllegalArgumentException> { recoveryEntry().readProcessRecord(DeploymentType.LOCAL) }
        assertFailsWith<IllegalArgumentException> { recoveryEntry().readProcessRecord(DeploymentType.DOCKER) }
    }

    // onExit completes before the cache entry is deleted, ports are released and cleanup-complete is published.
    private fun assertRecoveredAndCleanedUp(runningDirectory: Path?) {
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")
        assertEquals(Path.of("/srv/lobby-7"), runningDirectory)
        assertEquals(
            listOf("test-network.server.server-1.stopped", "test-network.server.server-1.cleanup-complete"),
            nats.topics(),
        )
        val stopped = InternalServerStoppedEvent.parseFrom(nats.published.first().second)
        assertEquals(0, stopped.exitCode)
        assertFalse(stopped.crashed)
        assertEquals("UNKNOWN", stopped.reason)
        assertFalse(cacheRoot.resolve("deployment/server-1.yml").exists())
    }

    private fun recordOf(type: DeploymentType) =
        DeploymentInformationCache(cacheRoot).get("server-1").readProcessRecord(type)

    private fun recoveryEntry() = BasicConfigurationNode.root().apply {
        node("nice-id").set("Lobby-7")
        node("port").set(25565)
        node("server-dir").set("/srv/lobby-7")
        node("deployed").set(true)
    }

    // The keys a screen/tmux deployment wrote before the launch refactor.
    private fun oldLocalCacheEntry(process: ProcessHandle, ports: List<Int>) = BasicConfigurationNode.root().apply {
        node("deployment-type").set("LOCAL")
        node("nice-id").set("Lobby-7")
        node("port").set(ports[0])
        node("dynamic-ports", "voicechat").set(ports[1])
        node("server-dir").set("/srv/lobby-7")
        node("process-id").set(process.pid())
        node("start-time").set(process.info().startInstant().get().toEpochMilli())
        node("deployed").set(true)
    }

    private fun freePorts(count: Int): List<Int> {
        val ports = List(count) { portFinder.findAvailablePort(20_000..60_000, "test") }
        portFinder.releasePorts(ports, "test")
        return ports
    }

    private fun deployments(): ServerDeployments {
        val localHost = host(DeploymentType.LOCAL)
        val hosts = mapOf(DeploymentType.LOCAL to localHost, DeploymentType.DOCKER to host(DeploymentType.DOCKER))
        return ServerDeployments(context, configuredType = DeploymentType.LOCAL, hosts = hosts)
    }

    private fun deployment(type: DeploymentType) = ServerDeployment("server-1", "Lobby-7", host(type), context)

    private fun recoverDeployment(type: DeploymentType): ServerDeployment {
        val record = recordOf(type)
        val deployment = deployment(type)
        deployment.recover(record, host(type).recover(record.name, record.ref), setOf(25565))
        return deployment
    }

    private fun host(type: DeploymentType) = when (type) {
        DeploymentType.LOCAL -> TerminalHost(multiplexer = null, findJava = findJava)
        DeploymentType.DOCKER -> DockerHost(missingContainerDocker.createCli())
    }

    private fun deploymentInformation() = BasicConfigurationNode.root().apply { node("port").set(25565) }

    private fun javaPayload(jar: Path) =
        "exec ./start-wrapper --command \"java -Xmx1024M -Xms512M -Dexample=true -jar ${jar.fileName}" +
            " nogui --port 25565 --motd \$SERVER_MOTD\"" + WRAPPER_FLAGS

    // A JDK reached through a link, like /usr/bin/java; returns its real location.
    private fun fakeJdk(): Path {
        val jdk = Files.createTempDirectory(cacheRoot, "jdk")
        val java = Files.createFile(Files.createDirectories(jdk.resolve("bin")).resolve("java"))
        java.toFile().setExecutable(true)
        return jdk.toRealPath()
    }

    private fun wrapperFlags() = startWrapper.buildFlags(StartServerInformation(request(), port = 25565))

    // The steps ServerDeployment.launch takes between the start workflows and the start: download the server file,
    // build the launch spec, place the server file and the start wrapper.
    private fun prepareStart(information: StartServerInformation, directory: Path, platform: Platform): PreparedStart {
        val baseConfig = information.startServerRequest.baseConfig()
        val serverFile = context.launchTools.fileDownloader.downloadIntoCache(cacheRoot, baseConfig)
        val spec = launchSpecBuilder.buildLaunchSpec(
            "Lobby-7",
            information,
            directory,
            serverFile,
            deploymentInformation(),
        )
        val serverFileName = ServerFiles.nameToPlaceUnlessAlreadyThere(serverFile, directory)
        if (serverFileName != null) {
            ServerFiles.placeServerFile(serverFile, directory)
        }
        startWrapper.extractAndCopyInto(directory, platform)
        return PreparedStart(spec, listOfNotNull(serverFileName, ServerStartWrapper.FILE_NAME))
    }

    private data class PreparedStart(
        val spec: LaunchSpec,
        val placedFiles: List<String>,
    )

    private fun requireStartWrapper() {
        check(startWrapperBuilt()) { "These tests need the start wrapper binaries; build with Go installed" }
    }

    private fun binaryRequest(binary: Path): StartServerRequest = request(
        binary,
        RuntimeConfig.newBuilder()
            .setType(RuntimeType.RUNTIME_TYPE_BINARY)
            .putWith("options", "--log-level debug")
            .putWith("args", "--port {{ runtime.port }}"),
    )

    private fun request(
        serverFile: Path = Path.of("/opt/servers/paper.jar"),
        runtime: RuntimeConfig.Builder = RuntimeConfig.newBuilder()
            .setType(RuntimeType.RUNTIME_TYPE_JAVA)
            .putWith("version", "21")
            .putWith("options", "[\"-Dexample=true\"]")
            .putWith("args", "nogui --port {{ runtime.port }} --motd \$SERVER_MOTD"),
    ): StartServerRequest {
        val baseConfig = BaseServerConfig.newBuilder()
            .setName("Lobby")
            .setType(ServerType.SERVER_TYPE_SERVER)
            .setMinMemory(512)
            .setMaxMemory(1024)
            .setMaxPlayers(50)
            .putProperties("motd", "hello")
            .putProperties("dynamic-port:voicechat", "24454")
            .setSourceConfig(
                SourceConfig.newBuilder().setSourceType(SourceType.SOURCE_TYPE_BLUEPRINT).setBlueprint(
                    BlueprintConfig.newBuilder().setServerUrl(serverFile.toString()).setRuntime(runtime),
                ),
            )
        return StartServerRequest.newBuilder()
            .setServerId("server-1")
            .setNumericalId(7)
            .setNetworkDisplayName("Test Network")
            .setNetworkSlug("test-network")
            .setServerGroup(ServerGroupConfig.newBuilder().setBaseConfig(baseConfig))
            .build()
    }

    private companion object {
        const val WRAPPER_FLAGS = " --network-id \"test-network\"" +
            " --nats-url \"nats://127.0.0.1:4222\" --server-host-id \"serverhost-1\"" +
            " --server-id \"server-1\" --server-address \"10.0.0.5:25565\" --max-memory \"1024\""

        val EXPECTED_ENVIRONMENT = listOf(
            "SIMPLECLOUD_NATS_URL" to "nats://127.0.0.1:4222",
            "SIMPLECLOUD_CONTROLLER_URL" to "http://controller:8080",
            "SIMPLECLOUD_NETWORK_ID" to "test-network",
            "SIMPLECLOUD_NETWORK_SECRET" to "test-secret",
            "SIMPLECLOUD_NETWORK_DISPLAY_NAME" to "Test Network",
            "SIMPLECLOUD_NETWORK_SLUG" to "test-network",
            "SIMPLECLOUD_UNIQUE_ID" to "server-1",
            "SIMPLECLOUD_SERVER_NAME" to "Lobby-7",
            "SIMPLECLOUD_PORT" to "25565",
            "SIMPLECLOUD_GROUP" to "Lobby",
            "SIMPLECLOUD_NUMERICAL_ID" to "7",
            "SIMPLECLOUD_TYPE" to "SERVER_TYPE_SERVER",
            "SIMPLECLOUD_MIN_MEMORY" to "512",
            "SIMPLECLOUD_MAX_MEMORY" to "1024",
            "SIMPLECLOUD_MAX_PLAYERS" to "50",
            "SIMPLECLOUD_motd" to "hello",
            "SIMPLECLOUD_dynamic-port-voicechat" to "24454",
        )
    }
}
