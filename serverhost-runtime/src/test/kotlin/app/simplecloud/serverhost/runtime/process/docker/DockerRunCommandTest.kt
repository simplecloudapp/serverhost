package app.simplecloud.serverhost.runtime.process.docker

import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.MemoryLimits
import app.simplecloud.serverhost.runtime.process.Program
import app.simplecloud.serverhost.runtime.process.PublishedPort
import app.simplecloud.serverhost.runtime.process.Runtime
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DockerRunCommandTest {

    @Test
    fun `java runs in the temurin image of its version`() {
        val program = Program(listOf("java", "-jar", "server.jar"), Runtime.Java("17"))

        assertEquals(
            listOf("run", "-d", "--name", "simplecloud-Lobby-7", "--cidfile", "/tmp/run/container-id") +
                listOf("--user", "1000:1001", "-p", "25565:25565", "-v", "/srv/lobby 7:/server") +
                listOf("-e", "HOME=/server", "-e", "A=b") +
                listOf("--memory=1638m", "--memory-reservation=716m", "-w", "/server", "eclipse-temurin:17-jdk") +
                listOf("java", "-jar", "server.jar"),
            buildDockerRunCommand(
                LaunchSpec(
                    "Lobby-7",
                    program,
                    Path.of("/srv/lobby 7"),
                    mapOf("A" to "b"),
                    listOf(PublishedPort(25565)),
                    MemoryLimits(limitMegabytes = 1638, reservationMegabytes = 716),
                ),
            ),
        )
    }

    @Test
    fun `without a user the container runs as the image's user`() {
        val spec = LaunchSpec("Lobby-7", Program(listOf("./server-binary")), Path.of("/srv"))
        val image = DockerRunCommand.selectImage(spec.program.runtime)

        val command = DockerRunCommand.build(spec, image, Path.of("/tmp/run/container-id"), user = null)

        assertFalse("--user" in command)
        assertTrue("HOME=/server" in command)
    }

    @Test
    fun `programs without a runtime run in buildpack-deps`() {
        assertEquals("buildpack-deps:noble-curl", DockerRunCommand.selectImage(Runtime.None))
    }

    @Test
    fun `without memory limits the container has none`() {
        val command = buildDockerRunCommand(LaunchSpec("Lobby-7", Program(listOf("./server-binary")), Path.of("/srv")))

        assertTrue(command.none { it.startsWith("--memory") })
        assertEquals(listOf("-w", "/server", "buildpack-deps:noble-curl", "./server-binary"), command.takeLast(4))
    }

    // As DockerHost runs it: with the image selected for the program's runtime, as the serverhost's user.
    private fun buildDockerRunCommand(spec: LaunchSpec): List<String> {
        val image = DockerRunCommand.selectImage(spec.program.runtime)
        val serverhostUser = ContainerUser(uid = 1000, gid = 1001)
        return DockerRunCommand.build(spec, image, Path.of("/tmp/run/container-id"), serverhostUser)
    }
}
