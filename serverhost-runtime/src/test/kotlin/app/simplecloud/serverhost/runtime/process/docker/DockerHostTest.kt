package app.simplecloud.serverhost.runtime.process.docker

import app.simplecloud.serverhost.runtime.process.LaunchFailure
import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.process.Program
import app.simplecloud.serverhost.runtime.process.docker.FakeDocker.Answer
import app.simplecloud.serverhost.runtime.test.startRecordingInfo
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DockerHostTest {

    @TempDir
    lateinit var directory: Path

    private val spec by lazy { LaunchSpec("Lobby-7", Program(listOf("./server-binary")), directory) }
    private val recordedRef = ProcessRef(FakeDocker.CONTAINER_ID, 1_700_000_000_000)

    @Test
    fun `an image that can't be pulled fails the start before a container is created`() {
        val docker = fakeDocker(mapOf("image" to Answer(1), "pull" to Answer(1)))

        val failure = assertFailsWith<LaunchFailure> { DockerHost(docker.createCli()).start(spec) }

        assertEquals(LaunchFailure.IMAGE_NOT_AVAILABLE, failure.reason)
        assertTrue(docker.calls().none { call -> call.startsWith("run") })
    }

    // A port already in use, for example: docker created the container but couldn't start it.
    @Test
    fun `a failed docker run removes the container it created`() {
        val docker = fakeDocker(mapOf("run" to Answer(125, "port is already allocated")))

        val failure = assertFailsWith<LaunchFailure> { DockerHost(docker.createCli()).start(spec) }

        assertEquals(LaunchFailure.FAILED_TO_START, failure.reason)
        assertTrue("rm ${FakeDocker.CONTAINER_ID}" in docker.calls(), docker.calls().toString())
    }

    // A container of that name may belong to another server, which must keep it.
    @Test
    fun `a failed docker run that created no container removes nothing`() {
        val docker = fakeDocker(mapOf("run" to Answer(125, "name is already in use")), runCreatesContainer = false)

        assertFailsWith<LaunchFailure> { DockerHost(docker.createCli()).start(spec) }

        assertTrue(docker.calls().none { call -> call.startsWith("rm") || call.startsWith("stop") })
    }

    // The system temp folder may be another one for Docker, such as the private /tmp of a Docker CLI installed as a
    // snap.
    @Test
    fun `docker run writes the cidfile into the server directory, which is cleaned up after the start`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))
        val expectedCidFile = directory.toAbsolutePath().resolve(".simplecloud").resolve("docker-container-id")

        DockerHost(docker.createCli()).start(spec)

        val runCall = docker.calls().single { call -> call.startsWith("run") }
        assertTrue("--cidfile $expectedCidFile " in runCall, runCall)
        assertFalse(expectedCidFile.exists())
    }

    // So the serverhost can delete the files the container writes into the server directory.
    @Test
    fun `a container runs as the serverhost's user`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))
        val serverhostUser = ContainerUser(uid = 1000, gid = 1001)

        DockerHost(docker.createCli(), serverhostUser = serverhostUser).start(spec)

        val runCall = docker.calls().single { call -> call.startsWith("run") }
        assertTrue(" --user 1000:1001 " in runCall, runCall)
    }

    // Rootless Docker maps the container's root to the user running Docker; another user couldn't write the files.
    @Test
    fun `under rootless docker a container runs as the image's root`() {
        val rootlessInfo = Answer(0, "[name=seccomp,profile=builtin name=rootless name=cgroupns]")
        val docker = fakeDocker(mapOf("info" to rootlessInfo, "inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))

        DockerHost(docker.createCli()).start(spec)

        val runCall = docker.calls().single { call -> call.startsWith("run") }
        assertFalse("--user" in runCall, runCall)
    }

    @Test
    fun `the first start logs who containers run as`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))
        val serverhostUser = ContainerUser(uid = 1000, gid = 1001)

        val infoLines = startRecordingInfo(DockerHost::class.java).use { recorded ->
            DockerHost(docker.createCli(), serverhostUser = serverhostUser).start(spec)
            recorded.messages.toList()
        }

        assertTrue("Containers run as 1000:1001" in infoLines, infoLines.toString())
    }

    @Test
    fun `the first start under rootless docker logs that containers run as the image's root`() {
        val rootlessInfo = Answer(0, "[name=seccomp,profile=builtin name=rootless name=cgroupns]")
        val docker = fakeDocker(mapOf("info" to rootlessInfo, "inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))

        val infoLines = startRecordingInfo(DockerHost::class.java).use { recorded ->
            DockerHost(docker.createCli()).start(spec)
            recorded.messages.toList()
        }

        assertTrue("Docker runs rootless; containers run as the image's root" in infoLines, infoLines.toString())
    }

    @Test
    fun `docker info runs only at the first start`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))
        val host = DockerHost(docker.createCli())

        host.start(spec)
        host.start(spec)

        val infoCalls = docker.calls().filter { call -> call.startsWith("info") }
        assertEquals(1, infoCalls.size, docker.calls().toString())
    }

    @Test
    fun `a failed rootless check is a warning, and the container runs as the serverhost's user`() {
        val unreachable = Answer(1, "Cannot connect to the Docker daemon. Is the docker daemon running?")
        val docker = fakeDocker(mapOf("info" to unreachable, "inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))
        val serverhostUser = ContainerUser(uid = 1000, gid = 1001)

        val warnings = startRecordingWarnings(DockerHost::class.java).use { recorded ->
            DockerHost(docker.createCli(), serverhostUser = serverhostUser).start(spec)
            recorded.messages.toList()
        }

        val expectedWarning = "Failed to ask docker info whether Docker runs rootless (exit code 1: " +
            "Cannot connect to the Docker daemon. Is the docker daemon running?). Containers run as 1000:1001"
        assertEquals(listOf(expectedWarning), warnings)
        val runCall = docker.calls().single { call -> call.startsWith("run") }
        assertTrue(" --user 1000:1001 " in runCall, runCall)
    }

    // Podman's `docker info` has no SecurityOptions, so it can't say whether it runs rootless.
    @Test
    fun `docker info without security options warns that podman isn't supported`() {
        val podmanError = "Error: template: info:1:2: executing \"info\" at <.SecurityOptions>: " +
            "can't evaluate field SecurityOptions in type *define.Info"
        val podmanInfo = Answer(125, podmanError)
        val docker = fakeDocker(mapOf("info" to podmanInfo, "inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))
        val serverhostUser = ContainerUser(uid = 1000, gid = 1001)

        val warnings = startRecordingWarnings(DockerHost::class.java).use { recorded ->
            DockerHost(docker.createCli(), serverhostUser = serverhostUser).start(spec)
            recorded.messages.toList()
        }

        val expectedWarning = "docker info has no SecurityOptions, so it can't tell whether Docker runs rootless. " +
            "Podman isn't supported. Containers run as 1000:1001"
        assertEquals(listOf(expectedWarning), warnings)
        val runCall = docker.calls().single { call -> call.startsWith("run") }
        assertTrue(" --user 1000:1001 " in runCall, runCall)
    }

    @Test
    fun `under rootless docker the image's root is selected`() {
        val serverhostUser = ContainerUser(uid = 1000, gid = 1001)

        val selected = selectContainerUser(RootlessCheck.Rootless, serverhostUser)

        assertNull(selected)
    }

    @Test
    fun `unless docker runs rootless the serverhost's user is selected`() {
        val serverhostUser = ContainerUser(uid = 1000, gid = 1001)
        val checks = listOf(RootlessCheck.NotRootless, RootlessCheck.NoSecurityOptions, RootlessCheck.Failed("timeout"))

        val selected = checks.map { check -> selectContainerUser(check, serverhostUser) }

        assertEquals(listOf(serverhostUser, serverhostUser, serverhostUser), selected)
    }

    // The file browser refuses to compress, delete or move a folder that contains a `.simplecloud` folder.
    @Test
    fun `a server directory without a simplecloud folder is left without one after the start`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))
        val internalDirectory = directory.resolve(".simplecloud")

        DockerHost(docker.createCli()).start(spec)

        assertFalse(internalDirectory.exists())
    }

    // Secret files live in the `.simplecloud` folder.
    @Test
    fun `a simplecloud folder that existed before the start is kept`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))
        val internalDirectory = directory.resolve(".simplecloud")
        internalDirectory.createDirectories()

        DockerHost(docker.createCli()).start(spec)

        assertTrue(internalDirectory.exists())
    }

    // Only the container this start created is removed, never one an interrupted earlier start wrote down.
    @Test
    fun `a cidfile left by an earlier start is deleted before docker runs`() {
        val leftoverCidFile = directory.resolve(".simplecloud").resolve("docker-container-id")
        leftoverCidFile.parent.createDirectories()
        leftoverCidFile.writeText("container-of-an-earlier-start")
        val docker = fakeDocker(mapOf("run" to Answer(125, "name is already in use")), runCreatesContainer = false)

        assertFailsWith<LaunchFailure> { DockerHost(docker.createCli()).start(spec) }

        assertTrue(docker.calls().none { call -> call.startsWith("rm") || call.startsWith("stop") })
    }

    @Test
    fun `a started container that isn't running is removed`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(0, "false")))

        val failure = assertFailsWith<LaunchFailure> { DockerHost(docker.createCli()).start(spec) }

        assertEquals("Container ${FakeDocker.CONTAINER_ID} of Lobby-7 is not running after its start", failure.message)
        assertTrue("rm ${FakeDocker.CONTAINER_ID}" in docker.calls(), docker.calls().toString())
    }

    // Tracking it would need a state Docker can't give, and it may not run.
    @Test
    fun `a started container whose state docker can't tell is removed, and the start says why`() {
        val unreachable = Answer(1, "Cannot connect to the Docker daemon. Is the docker daemon running?")
        val docker = fakeDocker(mapOf("inspect" to unreachable))

        val failure = assertFailsWith<LaunchFailure> { DockerHost(docker.createCli()).start(spec) }

        val expected = "Docker couldn't tell whether container ${FakeDocker.CONTAINER_ID} of Lobby-7 runs after its start"
        assertEquals(expected, failure.message)
        assertTrue("rm ${FakeDocker.CONTAINER_ID}" in docker.calls(), docker.calls().toString())
    }

    // Failing the start would leave the running container untracked, and its name would block later starts.
    @Test
    fun `a cidfile that can't be deleted after the start is logged, and the running container is tracked`() {
        // Root may delete it anyway.
        assumeFalse(System.getProperty("user.name") == "root")
        val lockCidFileFolder = "chmod a-w \"${'$'}(dirname \"${'$'}cidfile\")\""
        val answers = mapOf("inspect" to Answer(0, "true"), "wait" to Answer(0, "0"))
        val docker = FakeDocker(directory, answers, afterRun = lockCidFileFolder)
        val internalDirectory = directory.resolve(".simplecloud")

        val warnings = startRecordingWarnings(DockerHost::class.java)
        val running = try {
            warnings.use { DockerHost(docker.createCli()).start(spec) }
        } finally {
            internalDirectory.toFile().setWritable(true)
        }

        assertEquals(FakeDocker.CONTAINER_ID, running.ref.id)
        assertTrue(docker.calls().none { call -> call.startsWith("rm") || call.startsWith("stop") })
        val cidFile = directory.toAbsolutePath().resolve(".simplecloud").resolve("docker-container-id")
        val warning = warnings.messages.single()
        assertTrue(warning.startsWith("Failed to delete the cidfile $cidFile or its folder after the start: "), warning)
    }

    @Test
    fun `a started container is tracked by its ID`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(0, "true"), "wait" to Answer(0, "0")))

        val running = DockerHost(docker.createCli()).start(spec)

        assertEquals(FakeDocker.CONTAINER_ID, running.ref.id)
        assertEquals(0, running.exit.get(10, TimeUnit.SECONDS))
    }

    @Test
    fun `removing a recovered container that isn't running removes it`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(0, "false")))
        val recovered = DockerHost(docker.createCli()).recover("Lobby-7", recordedRef)

        recovered.remove()

        assertTrue(recovered.exit.isDone)
        assertTrue("rm ${FakeDocker.CONTAINER_ID}" in docker.calls(), docker.calls().toString())
    }

    @Test
    fun `a container docker doesn't know counts as exited`() {
        val docker = fakeDocker(mapOf("inspect" to Answer(1, "Error: No such object: ${FakeDocker.CONTAINER_ID}")))

        val recovered = DockerHost(docker.createCli()).recover("Lobby-7", recordedRef)

        assertTrue(recovered.exit.isDone)
    }

    // Cleaning up a container that still runs would remove the files of a running server.
    @Test
    fun `a container whose state docker can't tell is tracked as running`() {
        val unreachable = Answer(1, "Cannot connect to the Docker daemon. Is the docker daemon running?")
        val docker = fakeDocker(mapOf("inspect" to unreachable, "wait" to unreachable))

        val recovered = DockerHost(docker.createCli()).recover("Lobby-7", recordedRef)
        awaitCall(docker, "wait ${FakeDocker.CONTAINER_ID}")

        assertFalse(recovered.exit.isDone)
    }

    private fun fakeDocker(answers: Map<String, Answer>, runCreatesContainer: Boolean = true) =
        FakeDocker(directory, answers, runCreatesContainer)

    private fun awaitCall(docker: FakeDocker, call: String) {
        val deadline = System.currentTimeMillis() + 5_000
        while (call !in docker.calls() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertTrue(call in docker.calls(), docker.calls().toString())
        // The watcher handles the answer after the call is recorded.
        Thread.sleep(200)
    }
}
