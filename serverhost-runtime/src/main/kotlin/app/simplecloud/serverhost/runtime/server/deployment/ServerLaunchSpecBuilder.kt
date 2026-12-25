package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.network.NetworkCredentials
import app.simplecloud.serverhost.runtime.process.JavaHeap
import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.MemoryLimits
import app.simplecloud.serverhost.runtime.process.Program
import app.simplecloud.serverhost.runtime.process.PublishedPort
import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.deployment.wrapper.ServerStartWrapper
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.RuntimeConfig
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Path

/**
 * Builds the [LaunchSpec] of a controller server start, the same for every host: the server command, run under the
 * start wrapper, with the server's environment, ports and memory limits. Builds only; it touches no files. The command
 * runs in the server directory, so every path in it is relative to it.
 */
class ServerLaunchSpecBuilder(
    private val networkCredentials: NetworkCredentials,
    private val natsUrl: String,
    private val controllerUrl: String,
    private val startWrapper: ServerStartWrapper,
) {

    /**
     * @param serverFile the server file the command runs, placed into [serverDirectory] as its
     * [CachedServerFile.fileName] (see [ServerFiles])
     * @param deploymentInformation what blueprint arguments may refer to, such as `{{ runtime.port }}`
     */
    fun buildLaunchSpec(
        niceId: String,
        information: StartServerInformation,
        serverDirectory: Path,
        serverFile: CachedServerFile,
        deploymentInformation: ConfigurationNode,
    ): LaunchSpec {
        val baseConfig = information.startServerRequest.baseConfig()
        val serverProgram = buildServerProgram(baseConfig, serverFile, deploymentInformation)
        val wrappedProgram = startWrapper.wrap(serverProgram, information)
        val environment = buildEnvironment(information)
        val ports = listPublishedPorts(information)
        val memoryLimits = calculateMemoryLimits(baseConfig)
        return LaunchSpec(niceId, wrappedProgram, serverDirectory, environment, ports, memoryLimits)
    }

    /**
     * Builds the program of [serverFile] with the blueprint's options and arguments and the configured heap, such as
     * `java -Xmx… -Xms… <options> -jar <jar> <args>`, `java -Xmx… -Xms… <options> @<argument file> <args>` or
     * `./server-binary <options> <args>`.
     */
    internal fun buildServerProgram(
        baseConfig: BaseServerConfig,
        serverFile: CachedServerFile,
        deploymentInformation: ConfigurationNode,
    ): Program {
        val runtime = baseConfig.sourceConfig.blueprint.runtime
        val options = resolveArguments(runtime, OPTIONS_KEY, deploymentInformation)
        val arguments = resolveArguments(runtime, ARGUMENTS_KEY, deploymentInformation)
        val heap = JavaHeap(baseConfig.minMemory, baseConfig.maxMemory)
        return serverFile.buildProgram(heap, options, arguments)
    }

    internal fun buildEnvironment(information: StartServerInformation): Map<String, String> {
        val serverVariables = buildServerVariables(information)
        return buildMap {
            put("SIMPLECLOUD_NATS_URL", natsUrl)
            put("SIMPLECLOUD_CONTROLLER_URL", controllerUrl)
            put("SIMPLECLOUD_NETWORK_ID", networkCredentials.networkId)
            put("SIMPLECLOUD_NETWORK_SECRET", networkCredentials.networkSecret)
            putAll(serverVariables)
        }
    }

    // The main port uses Docker's default protocol; dynamic ports are published for TCP and UDP.
    internal fun listPublishedPorts(information: StartServerInformation): List<PublishedPort> {
        val mainPort = PublishedPort(information.port)
        val dynamicPorts = information.dynamicPorts.values.sorted().map { port ->
            PublishedPort(port, setOf(PublishedPort.Protocol.TCP, PublishedPort.Protocol.UDP))
        }
        return listOf(mainPort) + dynamicPorts
    }

    private fun resolveArguments(
        runtime: RuntimeConfig,
        key: String,
        deploymentInformation: ConfigurationNode,
    ): List<String> = RuntimeArgumentResolver.resolve(runtime.withMap[key], deploymentInformation)

    // Docker's memory limits leave headroom for runtime and native memory outside the configured allocation.
    private fun calculateMemoryLimits(baseConfig: BaseServerConfig): MemoryLimits {
        val limit = baseConfig.maxMemory * MEMORY_MULTIPLIER
        val reservation = baseConfig.minMemory * RESERVATION_MULTIPLIER
        return MemoryLimits(limitMegabytes = limit.toInt(), reservationMegabytes = reservation.toInt())
    }

    private companion object {
        private const val OPTIONS_KEY = "options"
        private const val ARGUMENTS_KEY = "args"
        private const val MEMORY_MULTIPLIER = 1.6
        private const val RESERVATION_MULTIPLIER = 1.4
    }
}
