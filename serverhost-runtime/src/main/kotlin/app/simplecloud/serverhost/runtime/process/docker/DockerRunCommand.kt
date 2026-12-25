package app.simplecloud.serverhost.runtime.process.docker

import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.MemoryLimits
import app.simplecloud.serverhost.runtime.process.PublishedPort
import app.simplecloud.serverhost.runtime.process.Runtime
import java.nio.file.Path

/**
 * The arguments of the `docker run` command for a [LaunchSpec], without the `docker` executable: the cidfile, the user,
 * published ports, the working directory mounted at [CONTAINER_DIRECTORY], environment, memory limits, then the image
 * and the program's command in exec form.
 */
internal object DockerRunCommand {

    // Where containers mount the working directory; also their working directory.
    private const val CONTAINER_DIRECTORY = "/server"

    // Ubuntu 24.04 with the native libraries typical binaries need, plus CA certificates for TLS connections.
    private const val NATIVE_RUNTIME_IMAGE = "buildpack-deps:noble-curl"

    /**
     * Selects the image that provides [runtime]: Eclipse Temurin has `java` of its version on `PATH`.
     */
    fun selectImage(runtime: Runtime): String = when (runtime) {
        is Runtime.Java -> "eclipse-temurin:${runtime.version}-jdk"
        Runtime.None -> NATIVE_RUNTIME_IMAGE
    }

    /**
     * Builds the arguments of the command that runs [spec] in a container of [image] (see [selectImage]). Docker
     * writes the ID of the container it creates into [cidFile], which must not exist yet.
     *
     * @param user who the program runs as; `null` runs it as the image's user, root in both images
     */
    fun build(spec: LaunchSpec, image: String, cidFile: Path, user: ContainerUser?): List<String> {
        val userOptions = buildUserOptions(user)
        val portOptions = spec.ports.flatMap(::buildPortOptions)
        val mountOptions = listOf("-v", "${spec.workingDirectory.toAbsolutePath()}:$CONTAINER_DIRECTORY")
        // A user ID without an entry in the image's /etc/passwd gets `/` as its home folder, which only root can write.
        // Programs that keep files in the folder HOME names keep them in the server directory instead.
        val homeOptions = listOf("-e", "HOME=$CONTAINER_DIRECTORY")
        val environmentOptions = spec.environment.flatMap { (key, value) -> listOf("-e", "$key=$value") }
        val memoryOptions = buildMemoryOptions(spec.memoryLimits)
        return buildList {
            addAll(listOf("run", "-d", "--name", "simplecloud-${spec.name}"))
            addAll(listOf("--cidfile", cidFile.toString()))
            addAll(userOptions)
            addAll(portOptions)
            addAll(mountOptions)
            addAll(homeOptions)
            addAll(environmentOptions)
            addAll(memoryOptions)
            addAll(listOf("-w", CONTAINER_DIRECTORY))
            add(image)
            addAll(spec.program.command)
        }
    }

    private fun buildUserOptions(user: ContainerUser?): List<String> = when (user) {
        null -> emptyList()
        else -> listOf("--user", user.formatForDocker())
    }

    // One `-p` per protocol, TCP before UDP; a port without protocols gets Docker's default.
    private fun buildPortOptions(port: PublishedPort): List<String> {
        val mapping = "${port.port}:${port.port}"
        val protocols = PublishedPort.Protocol.entries.filter { it in port.protocols }
        val mappings = when {
            protocols.isEmpty() -> listOf(mapping)
            else -> protocols.map { protocol -> "$mapping/${protocol.name.lowercase()}" }
        }
        return mappings.flatMap { protocolMapping -> listOf("-p", protocolMapping) }
    }

    private fun buildMemoryOptions(limits: MemoryLimits?): List<String> = when (limits) {
        null -> emptyList()
        else -> listOf("--memory=${limits.limitMegabytes}m", "--memory-reservation=${limits.reservationMegabytes}m")
    }
}
