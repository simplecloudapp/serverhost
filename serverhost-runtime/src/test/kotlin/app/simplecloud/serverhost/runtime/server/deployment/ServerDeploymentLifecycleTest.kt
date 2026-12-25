package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.action.ApplySecretsAction
import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.LaunchFailure
import app.simplecloud.serverhost.runtime.process.ProcessRecord
import app.simplecloud.serverhost.runtime.process.hasProcessRecord
import app.simplecloud.serverhost.runtime.process.readProcessRecord
import app.simplecloud.serverhost.runtime.process.writeProcessRecord
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.server.deployment.port.PortFinder
import app.simplecloud.serverhost.runtime.server.deployment.wrapper.StartWrapperExtractor
import app.simplecloud.serverhost.runtime.test.EXECUTABLE_MODE
import app.simplecloud.serverhost.runtime.test.READABLE_MODE
import app.simplecloud.serverhost.runtime.test.RecordingNatsSender
import app.simplecloud.serverhost.runtime.test.TarFile
import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import app.simplecloud.serverhost.runtime.test.startWrapperBuilt
import app.simplecloud.serverhost.runtime.test.testDeploymentContext
import app.simplecloud.serverhost.runtime.test.testWorkflows
import app.simplecloud.serverhost.runtime.test.writeTarGz
import app.simplecloud.serverhost.runtime.test.writeZip
import app.simplecloud.serverhost.workflows.Workflows
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.repository.WorkflowRepository
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.BlueprintConfig
import build.buf.gen.simplecloud.controller.v2.InternalServerStoppedEvent
import build.buf.gen.simplecloud.controller.v2.PersistentServerConfig
import build.buf.gen.simplecloud.controller.v2.RuntimeConfig
import build.buf.gen.simplecloud.controller.v2.RuntimeType
import build.buf.gen.simplecloud.controller.v2.ServerGroupConfig
import build.buf.gen.simplecloud.controller.v2.ServerType
import build.buf.gen.simplecloud.controller.v2.SourceConfig
import build.buf.gen.simplecloud.controller.v2.SourceType
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import build.buf.gen.simplecloud.controller.v2.WorkflowConfig
import build.buf.gen.simplecloud.controller.v2.WorkflowTriggers
import kotlinx.coroutines.CoroutineScope
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerDeploymentLifecycleTest {

    private val tempDir = Files.createTempDirectory("ServerDeploymentLifecycleTest")
    private val cacheRoot = Files.createTempDirectory(tempDir, "deployment-lifecycle")
    private val nats = RecordingNatsSender()
    private val host = FakeProcessHost()
    private val portFinder = PortFinder()
    private val context =
        testDeploymentContext(
            cacheRoot,
            nats,
            workflows = testWorkflows(listOf(ApplySecretsAction(SecretFileAccessCoordinator()))),
            portFinder = portFinder,
        )
    private val deployment = ServerDeployment("server-1", "Lobby-7", host, context)
    private val port = findFreePort()
    private val jar = Files.writeString(
        Files.createDirectories(cacheRoot.resolve("servers")).resolve("PAPER.jar"),
        "jar",
    )

    @AfterTest
    fun deleteTempDir() {
        tempDir.toFile().deleteRecursively()
    }

    // Every server start runs under the start wrapper, whose binaries are built with Go.
    @BeforeTest
    fun requireStartWrapper() {
        check(startWrapperBuilt()) { "These tests need the start wrapper binaries; build with Go installed" }
    }

    @Test
    fun `deploy starts the process and records it in the cache entry`() {
        assertTrue(deployment.deploy(request()))

        val spec = host.startedSpec.get()!!
        assertEquals("Lobby-7", spec.name)
        assertEquals(cacheRoot.resolve("running/Lobby/Lobby-7"), spec.workingDirectory)
        assertEquals(cacheRoot.resolve("running/Lobby/Lobby-7"), deployment.serverDirectory)
        val entry = DeploymentInformationCache(cacheRoot).get("server-1")
        assertEquals(4242, entry.node("process-id").long)
        assertEquals(1_700_000_000_000, entry.node("start-time").long)
        assertTrue(entry.node("deployed").boolean)
        assertEquals("LOCAL", entry.node("deployment-type").string)
        assertEquals(listOf(jar.fileName.toString(), "start-wrapper"), entry.readPlacedFiles())
        assertEquals(listOf("test-network.server.server-1.starting"), nats.topics())
        assertFalse(deployment.onExit().isDone)
    }

    @Test
    fun `cleanup removes only the files placed for the start`() {
        val directory = Files.createDirectories(cacheRoot.resolve("running/Lobby/Lobby-7"))
        Files.writeString(directory.resolve("server.properties"), "motd=hello")
        assertTrue(deployment.deploy(request()))
        assertTrue(Files.isSameFile(jar, directory.resolve(jar.fileName)))
        assertTrue(Files.exists(directory.resolve("start-wrapper")))

        host.process.exit.complete(0)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertFalse(Files.exists(directory.resolve(jar.fileName)))
        assertFalse(Files.exists(directory.resolve("start-wrapper")))
        assertTrue(Files.exists(directory.resolve("server.properties")))
        assertTrue(Files.exists(jar))
    }

    @Test
    fun `a binary archive's libraries are placed beside it and removed after the stop`() {
        val directory = Files.createDirectories(cacheRoot.resolve("running/Lobby/Lobby-7"))
        val archive = writeTarGz(
            cacheRoot.resolve("calcite-linux-x64.tar.gz"),
            TarFile("calcite/calcite", "binary", EXECUTABLE_MODE),
            TarFile("calcite/libwasmtime.so", "library", READABLE_MODE),
        )
        val binaryRuntime = RuntimeConfig.newBuilder().setType(RuntimeType.RUNTIME_TYPE_BINARY)

        assertTrue(deployment.deploy(request(serverFile = archive, runtime = binaryRuntime)))

        val entry = DeploymentInformationCache(cacheRoot).get("server-1")
        assertEquals(listOf("server-binary", "libwasmtime.so", "start-wrapper"), entry.readPlacedFiles())
        assertEquals("binary", Files.readString(directory.resolve("server-binary")))
        assertEquals("library", Files.readString(directory.resolve("libwasmtime.so")))

        host.process.exit.complete(0)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertFalse(Files.exists(directory.resolve("server-binary")))
        assertFalse(Files.exists(directory.resolve("libwasmtime.so")))
        assertFalse(Files.exists(directory.resolve("start-wrapper")))
    }

    @Test
    fun `a Java archive starts from its argument file, and its libraries are removed after the stop`() {
        val directory = Files.createDirectories(cacheRoot.resolve("running/Lobby/Lobby-7"))
        val ownLibrary = directory.resolve("libraries/own.jar")
        Files.createDirectories(ownLibrary.parent)
        Files.writeString(ownLibrary, "own")
        val archive = writeZip(
            cacheRoot.resolve("server.jar.zip"),
            "server.jar" to "launcher",
            "libraries/net/neoforge/unix_args.txt" to "arguments",
            "libraries/net/neoforge/neoforge.jar" to "library",
        )

        assertTrue(deployment.deploy(request(serverFile = archive)))

        val wrappedCommand = host.startedSpec.get()!!.program.command.last()
        assertTrue("java -Xmx1024M -Xms512M @libraries/net/neoforge/unix_args.txt" in wrappedCommand, wrappedCommand)
        val placedFolder = directory.resolve("libraries/net/neoforge")
        assertEquals("arguments", Files.readString(placedFolder.resolve("unix_args.txt")))
        assertEquals("library", Files.readString(placedFolder.resolve("neoforge.jar")))
        assertFalse(Files.exists(directory.resolve("server.jar")))

        host.process.exit.complete(0)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertEquals(listOf(ownLibrary), directory.resolve("libraries").listDirectoryEntries())
    }

    @Test
    fun `a persistent server's placed files are removed too`() {
        val directory = cacheRoot.resolve("running/persistent/Lobby")
        assertTrue(deployment.deploy(request(persistent = true)))
        assertEquals(directory, deployment.serverDirectory)
        assertTrue(Files.exists(directory.resolve("start-wrapper")))

        host.process.exit.complete(0)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    // Persistent Docker directories of older versions hold copies of the jar, which the blueprint's jar must replace.
    @Test
    fun `another file with the jar's name is replaced with a warning and removed after the stop`() {
        val directory = Files.createDirectories(cacheRoot.resolve("running/persistent/Lobby"))
        val ownFile = Files.writeString(directory.resolve(jar.fileName), "own jar")

        startRecordingWarnings(ServerFiles::class.java).use { warnings ->
            assertTrue(deployment.deploy(request(persistent = true)))
            assertTrue(warnings.messages.single().contains(ownFile.toString()))
        }
        assertTrue(Files.isSameFile(jar, ownFile))
        host.process.exit.complete(0)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertFalse(Files.exists(ownFile))
        assertEquals("jar", Files.readString(jar))
    }

    @Test
    fun `a link to the jar left by an earlier start is removed after the stop`() {
        val directory = Files.createDirectories(cacheRoot.resolve("running/persistent/Lobby"))
        val leftoverLink = Files.createLink(directory.resolve(jar.fileName), jar)

        assertTrue(deployment.deploy(request(persistent = true)))
        val entry = DeploymentInformationCache(cacheRoot).get("server-1")
        assertEquals(listOf(jar.fileName.toString(), "start-wrapper"), entry.readPlacedFiles())
        host.process.exit.complete(0)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertFalse(Files.exists(leftoverLink))
        assertFalse(Files.exists(directory.resolve("start-wrapper")))
        assertEquals("jar", Files.readString(jar))
    }

    // The start can take minutes (image pull); a serverhost stopped meanwhile must still find the placed files.
    @Test
    fun `placed files are in the cache entry before the process starts`() {
        host.holdStart()
        val deployed = CompletableFuture.supplyAsync { deployment.deploy(request()) }
        host.awaitStart()

        val entry = DeploymentInformationCache(cacheRoot).get("server-1")
        assertEquals(listOf(jar.fileName.toString(), "start-wrapper"), entry.readPlacedFiles())
        assertFalse(entry.hasProcessRecord())
        host.releaseStart()

        assertTrue(deployed.get(10, TimeUnit.SECONDS))
    }

    @Test
    fun `a recovered server removes the files recorded as placed`() {
        val directory = Files.createDirectories(cacheRoot.resolve("running/Lobby/Lobby-7"))
        listOf("PAPER.jar", "start-wrapper", "server.properties").forEach { name ->
            Files.writeString(directory.resolve(name), name)
        }
        val entry = BasicConfigurationNode.root()
        entry.writeProcessRecord(ProcessRecord("Lobby-7", DeploymentType.LOCAL, host.process.ref, directory))
        entry.writePlacedFiles(listOf("PAPER.jar", "start-wrapper"))
        DeploymentInformationCache(cacheRoot).save("server-1", entry)

        val recovered = DeploymentInformationCache(cacheRoot).get("server-1")
        val record = recovered.readProcessRecord(DeploymentType.LOCAL)
        deployment.recover(record, host.recover(record.name, record.ref), setOf(port))
        host.process.exit.complete(0)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertEquals(listOf(directory.resolve("server.properties")), directory.listDirectoryEntries())
    }

    @Test
    fun `a failed start removes the placed files`() {
        host.failure.set(LaunchFailure(LaunchFailure.IMAGE_NOT_AVAILABLE, "no image"))

        assertFalse(deployment.deploy(request()))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertEquals(emptyList(), cacheRoot.resolve("running/Lobby/Lobby-7").listDirectoryEntries())
    }

    // The start wrapper is copied into the server directory before its check finds the cached copy too small.
    @Test
    fun `a file whose placement fails after writing it is removed`() {
        val cachedWrapper = StartWrapperExtractor().extractWrapper(cacheRoot, host.platform)
        Files.writeString(cachedWrapper, "too small to be the start wrapper")

        assertFalse(deployment.deploy(request()))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertEquals(emptyList(), cacheRoot.resolve("running/Lobby/Lobby-7").listDirectoryEntries())
    }

    @Test
    fun `stop requested while the process starts is applied once it has started`() {
        host.holdStart()
        val deployed = CompletableFuture.supplyAsync { deployment.deploy(request()) }
        host.awaitStart()

        deployment.stop()
        assertEquals(0, host.process.stops.get())
        host.releaseStart()

        assertTrue(deployed.get(10, TimeUnit.SECONDS))
        assertEquals(1, host.process.stops.get())
        deployment.onExit().get(5, TimeUnit.SECONDS)
    }

    @Test
    fun `exit cleans up, removes the process and releases the ports`() {
        assertTrue(deployment.deploy(request()))

        host.process.exit.complete(0)
        deployment.onExit().get(5, TimeUnit.SECONDS)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        val stopped = stoppedEvent()
        assertFalse(stopped.crashed)
        assertEquals("UNKNOWN", stopped.reason)
        assertEquals(1, host.process.removes.get())
        assertTrue(deployment.onExit().isDone)
        assertPortReleased()
        assertFalse(cacheRoot.resolve("deployment/server-1.yml").toFile().exists())
    }

    @Test
    fun `non-zero exit code is reported as a crash`() {
        assertTrue(deployment.deploy(request()))

        host.process.exit.complete(1)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertTrue(stoppedEvent().crashed)
    }

    @Test
    fun `stopping a process that already exited cleans up`() {
        assertTrue(deployment.deploy(request()))
        host.process.alive.set(false)

        deployment.stop()
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        val stopped = stoppedEvent()
        assertFalse(stopped.crashed)
        assertEquals("PROCESS_ALREADY_EXITED", stopped.reason)
    }

    @Test
    fun `launch failures report their reason`() {
        host.failure.set(LaunchFailure(LaunchFailure.IMAGE_NOT_AVAILABLE, "no image"))

        assertFalse(deployment.deploy(request()))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        val stopped = stoppedEvent()
        assertTrue(stopped.crashed)
        assertEquals("IMAGE_NOT_AVAILABLE", stopped.reason)
        assertPortReleased()
    }

    @Test
    fun `failing start workflows report PREPARE_FAILED`() {
        assertFalse(deployment.deploy(request(startWorkflows = listOf("missing/workflow"))))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        val stopped = stoppedEvent()
        assertTrue(stopped.crashed)
        assertEquals("PREPARE_FAILED", stopped.reason)
        assertNull(host.startedSpec.get())
        assertPortReleased()
    }

    @Test
    fun `stop workflows run after failing start workflows and see that the start failed`() {
        val recorder = RuntimeValueRecorder(START_FAILED_KEY)
        val deployment = deploymentWithStopWorkflow(recorder)

        val deployed = deployment.deploy(request(startWorkflows = listOf("test/fail"), stopWorkflows = STOP_WORKFLOWS))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertFalse(deployed)
        assertEquals(listOf(true), recorder.seenValues())
    }

    // The workflow executor turns only an Exception of a step into a failed step, so an Error ends the start workflows.
    @Test
    fun `stop workflows see what a start workflow wrote before it threw an Error`() {
        val recorder = RuntimeValueRecorder(WrittenThenErrorAction.WRITTEN_KEY)
        val deployment = deploymentWithStopWorkflow(recorder)
        val startWorkflows = listOf("test/write-then-throw-error")

        val deployed = deployment.deploy(request(startWorkflows = startWorkflows, stopWorkflows = STOP_WORKFLOWS))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertFalse(deployed)
        assertEquals(listOf(true), recorder.seenValues())
    }

    @Test
    fun `stop workflows after a start that fails once the start workflows finished see that the start failed`() {
        val recorder = RuntimeValueRecorder(START_FAILED_KEY)
        val deployment = deploymentWithStopWorkflow(recorder)
        host.failure.set(IllegalStateException("boom"))

        val deployed = deployment.deploy(request(stopWorkflows = STOP_WORKFLOWS))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertFalse(deployed)
        assertEquals(listOf(true), recorder.seenValues())
    }

    @Test
    fun `stop workflows of a server whose process started see that the start did not fail`() {
        val recorder = RuntimeValueRecorder(START_FAILED_KEY)
        val deployment = deploymentWithStopWorkflow(recorder)

        val deployed = deployment.deploy(request(stopWorkflows = STOP_WORKFLOWS))
        host.process.exit.complete(0)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertTrue(deployed)
        assertEquals(listOf(false), recorder.seenValues())
    }

    @Test
    fun `an entry that can't be saved after failing start workflows is logged and the workflows' failure reported`() {
        val deployment = deploymentWithStopWorkflow(RuntimeValueRecorder(START_FAILED_KEY))
        val workflowErrors = startRecordingErrors(ServerWorkflows::class.java)
        val deploymentErrors = startRecordingErrors(ServerDeployment::class.java)

        val deployed = workflowErrors.use {
            deploymentErrors.use {
                deployment.deploy(request(startWorkflows = listOf("test/break-entry-and-fail")))
            }
        }

        assertFalse(deployed)
        val expectedStart = "Failed to save the deployment entry of server server-1 after its start failed"
        assertTrue(workflowErrors.messages.single().startsWith(expectedStart), workflowErrors.messages.toString())
        val reportedFailure = deploymentErrors.exceptions.first()
        assertEquals("Start workflows failed", reportedFailure.cause?.message)
    }

    @Test
    fun `a cache entry that can't be read skips the placed files and stop workflows with one error`() {
        val recorder = RuntimeValueRecorder(START_FAILED_KEY)
        val deployment = deploymentWithStopWorkflow(recorder)
        val directory = cacheRoot.resolve("running/Lobby/Lobby-7")
        assertTrue(deployment.deploy(request(stopWorkflows = STOP_WORKFLOWS)))
        Files.writeString(cacheRoot.resolve("deployment/server-1.yml"), "placed-files: [unclosed")

        startRecordingErrors(ServerDeployment::class.java).use { errors ->
            host.process.exit.complete(0)
            nats.awaitTopic("test-network.server.server-1.cleanup-complete")

            val expectedStart = "The deployment entry of server server-1 can't be read; its placed files and stop " +
                "workflows are skipped, and $directory may be left behind: "
            assertTrue(errors.messages.single().startsWith(expectedStart), errors.messages.toString())
            assertEquals(emptyList(), errors.exceptions)
        }
        assertTrue(Files.exists(directory.resolve("start-wrapper")))
        assertEquals(emptyList(), recorder.seenValues())
    }

    @Test
    fun `failing to save the cache entry reports PREPARE_FAILED`() {
        Files.writeString(cacheRoot.resolve("deployment"), "not a directory")

        assertFalse(deployment.deploy(request()))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertEquals("PREPARE_FAILED", stoppedEvent().reason)
        assertNull(host.startedSpec.get())
        assertPortReleased()
    }

    @Test
    fun `a started process that can't be recorded is stopped`() {
        host.holdStart()
        val deployed = CompletableFuture.supplyAsync { deployment.deploy(request()) }
        host.awaitStart()
        replaceCacheEntryWithDirectory()
        host.releaseStart()

        assertFalse(deployed.get(10, TimeUnit.SECONDS))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertEquals(1, host.process.stops.get())
        assertEquals("FAILED_TO_START", stoppedEvent().reason)
    }

    @Test
    fun `cleanup after an unrecordable start waits until the process has exited`() {
        host.process.exitsOnStop.set(false)
        host.holdStart()
        val deployed = CompletableFuture.supplyAsync { deployment.deploy(request()) }
        host.awaitStart()
        replaceCacheEntryWithDirectory()
        host.releaseStart()

        assertFalse(deployed.get(10, TimeUnit.SECONDS))
        Thread.sleep(200)
        assertEquals(1, host.process.stops.get())
        assertTrue(nats.topics().none { it.endsWith(".stopped") || it.endsWith(".cleanup-complete") })
        assertFalse(deployment.onExit().isDone)

        host.process.exit.complete(null)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        val stopped = stoppedEvent()
        assertTrue(stopped.crashed)
        assertEquals("FAILED_TO_START", stopped.reason)
        assertEquals(1, host.process.removes.get())
        assertPortReleased()
    }

    @Test
    fun `a failed stop after an unrecordable start waits until the process has exited`() {
        host.process.stopFailure.set(IllegalStateException("failed to stop"))
        host.holdStart()
        val deployed = CompletableFuture.supplyAsync { deployment.deploy(request()) }
        host.awaitStart()
        val cacheEntry = replaceCacheEntryWithDirectory()
        host.releaseStart()

        assertFalse(deployed.get(10, TimeUnit.SECONDS))
        assertEquals(1, host.process.stops.get())
        assertTrue(nats.topics().none { it.endsWith(".stopped") || it.endsWith(".cleanup-complete") })
        assertFalse(deployment.onExit().isDone)
        assertEquals(0, host.process.removes.get())
        assertTrue(Files.exists(cacheEntry))
        assertFailsWith<RuntimeException> { portFinder.findAvailablePort(port..port, "test") }

        host.process.exit.complete(null)
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertTrue(stoppedEvent().crashed)
        assertEquals("FAILED_TO_START", stoppedEvent().reason)
        assertEquals(1, host.process.removes.get())
        assertPortReleased()
        assertFalse(Files.exists(cacheEntry))
    }

    @Test
    fun `invalid start port reports PORT_ALLOCATION_FAILED`() {
        assertFalse(deployment.deploy(request(startPort = "abc")))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        val stopped = stoppedEvent()
        assertTrue(stopped.crashed)
        assertEquals("PORT_ALLOCATION_FAILED", stopped.reason)
        assertNull(host.startedSpec.get())
    }

    @Test
    fun `other start failures report FAILED_TO_START`() {
        host.failure.set(IllegalStateException("boom"))

        assertFalse(deployment.deploy(request()))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        assertEquals("FAILED_TO_START", stoppedEvent().reason)
    }

    // Downloading the server file happens before any file is placed or any process exists.
    @Test
    fun `a failed download cleans up without starting anything`() {
        val missingJar = cacheRoot.resolve("missing/paper.jar")

        assertFalse(deployment.deploy(request(serverFile = missingJar)))
        nats.awaitTopic("test-network.server.server-1.cleanup-complete")

        val stopped = stoppedEvent()
        assertTrue(stopped.crashed)
        assertEquals("FAILED_TO_START", stopped.reason)
        assertNull(host.startedSpec.get())
        assertFalse(cacheRoot.resolve("deployment/server-1.yml").toFile().exists())
        assertPortReleased()
    }

    @Test
    fun `stop without a deployment does nothing`() {
        deployment.stop()

        assertTrue(nats.published.isEmpty())
        assertEquals(0, host.process.stops.get())
    }

    // A deployment whose workflows are `test/fail`, which fails, `test/break-entry-and-fail`, which makes the cache
    // entry unwritable and fails, `test/write-then-throw-error`, which writes a value and throws an Error, and
    // `test/record`, which records the value [recorder] reads.
    private fun deploymentWithStopWorkflow(recorder: RuntimeValueRecorder): ServerDeployment {
        val workflowsDirectory = Files.createTempDirectory(tempDir, "deployment-workflows")
        val testWorkflowsDirectory = Files.createDirectories(workflowsDirectory.resolve("test"))
        val entryBreaker = EntryBreakingFailingAction { replaceCacheEntryWithDirectory() }
        Files.writeString(testWorkflowsDirectory.resolve("fail.yml"), workflowOf("fail", FailingAction.IDENTIFIER))
        val breakEntryWorkflow = workflowOf("break-entry-and-fail", EntryBreakingFailingAction.IDENTIFIER)
        Files.writeString(testWorkflowsDirectory.resolve("break-entry-and-fail.yml"), breakEntryWorkflow)
        val writeThenErrorWorkflow = workflowOf("write-then-throw-error", WrittenThenErrorAction.IDENTIFIER)
        Files.writeString(testWorkflowsDirectory.resolve("write-then-throw-error.yml"), writeThenErrorWorkflow)
        Files.writeString(testWorkflowsDirectory.resolve("record.yml"), workflowOf("record", recorder.getIdentifier()))
        val repository = WorkflowRepository(workflowsDirectory, CoroutineScope(EmptyCoroutineContext))
        val actions = listOf(
            ApplySecretsAction(SecretFileAccessCoordinator()),
            FailingAction(),
            entryBreaker,
            WrittenThenErrorAction(),
            recorder,
        )
        val workflows = Workflows(repository, actions)
        workflows.loadAndWatchWorkflows()
        val context = testDeploymentContext(cacheRoot, nats, workflows = workflows, portFinder = portFinder)
        return ServerDeployment("server-1", "Lobby-7", host, context)
    }

    private fun workflowOf(name: String, action: String): String {
        return """
            name: $name
            steps:
              - name: $name
                uses: $action
        """.trimIndent()
    }

    private class FailingAction : WorkflowAction {
        override fun getIdentifier(): String = IDENTIFIER

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult = ExecutionResult.failure("failed on purpose")

        companion object {
            const val IDENTIFIER = "test/fail"
        }
    }

    private class EntryBreakingFailingAction(private val breakEntry: () -> Unit) : WorkflowAction {
        override fun getIdentifier(): String = IDENTIFIER

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            breakEntry()
            return ExecutionResult.failure("failed on purpose")
        }

        companion object {
            const val IDENTIFIER = "test/break-entry-and-fail"
        }
    }

    // Writes true at WRITTEN_KEY into the deployment information, then throws an Error.
    private class WrittenThenErrorAction : WorkflowAction {
        override fun getIdentifier(): String = IDENTIFIER

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            context.withRuntimeConfig { runtimeConfig -> runtimeConfig.node(WRITTEN_KEY).set(true) }
            throw ErrorThrownOnPurpose()
        }

        companion object {
            const val IDENTIFIER = "test/write-then-throw-error"
            const val WRITTEN_KEY = "written-by-start"
        }
    }

    private class ErrorThrownOnPurpose : Error("thrown on purpose")

    // Records the boolean value at [key] in the deployment information of every run.
    private class RuntimeValueRecorder(private val key: String) : WorkflowAction {
        private val seen = CopyOnWriteArrayList<Boolean?>()

        fun seenValues(): List<Boolean?> = seen.toList()

        override fun getIdentifier(): String = "test/record-runtime-value"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            val value = context.withRuntimeConfig { runtimeConfig ->
                runtimeConfig.node(key).get(Boolean::class.javaObjectType)
            }
            seen.add(value)
            return ExecutionResult.success()
        }
    }

    // Saving the process record then fails, after the process has started.
    private fun replaceCacheEntryWithDirectory(): Path {
        val cacheEntry = cacheRoot.resolve("deployment/server-1.yml")
        Files.delete(cacheEntry)
        Files.createDirectory(cacheEntry)
        return cacheEntry
    }

    // Reserving the port only succeeds once the deployment has released it; the reservation is released right away.
    private fun assertPortReleased() {
        val reserved = portFinder.findAvailablePort(port..port, "test")
        portFinder.releasePort(reserved, "test")
        assertEquals(port, reserved)
    }

    private fun findFreePort(): Int {
        val freePort = portFinder.findAvailablePort(30_000..40_000, "test")
        portFinder.releasePort(freePort, "test")
        return freePort
    }

    private fun stoppedEvent(): InternalServerStoppedEvent {
        val (topic, payload) = nats.published.first { it.first.endsWith(".stopped") }
        assertEquals("test-network.server.server-1.stopped", topic)
        return InternalServerStoppedEvent.parseFrom(payload)
    }

    private companion object {
        val STOP_WORKFLOWS = listOf("test/record")

        const val START_FAILED_KEY = "start-failed"
    }

    private fun request(
        startPort: String = port.toString(),
        startWorkflows: List<String> = emptyList(),
        stopWorkflows: List<String> = emptyList(),
        serverFile: Path = jar,
        persistent: Boolean = false,
        runtime: RuntimeConfig.Builder = RuntimeConfig.newBuilder()
            .setType(RuntimeType.RUNTIME_TYPE_JAVA)
            .putWith("version", "21"),
    ): StartServerRequest {
        val baseConfig = BaseServerConfig.newBuilder()
            .setName("Lobby")
            .setType(ServerType.SERVER_TYPE_SERVER)
            .setMinMemory(512)
            .setMaxMemory(1024)
            .putProperties("start-port", startPort)
            .setWorkflows(
                WorkflowConfig.newBuilder().setWhen(
                    WorkflowTriggers.newBuilder().addAllStart(startWorkflows).addAllStop(stopWorkflows),
                ),
            )
            .setSourceConfig(
                SourceConfig.newBuilder().setSourceType(SourceType.SOURCE_TYPE_BLUEPRINT).setBlueprint(
                    BlueprintConfig.newBuilder().setServerUrl(serverFile.toString()).setRuntime(runtime),
                ),
            )
        val request = StartServerRequest.newBuilder()
            .setServerId("server-1")
            .setNumericalId(7)
        val requestWithConfig = when {
            persistent -> request.setPersistentServer(PersistentServerConfig.newBuilder().setBaseConfig(baseConfig))
            else -> request.setServerGroup(ServerGroupConfig.newBuilder().setBaseConfig(baseConfig))
        }
        return requestWithConfig.build()
    }
}
