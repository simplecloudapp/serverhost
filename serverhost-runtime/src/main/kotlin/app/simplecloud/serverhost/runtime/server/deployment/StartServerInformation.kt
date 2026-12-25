package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.deployment.port.ServerPortAllocator
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import java.util.concurrent.atomic.AtomicReference

/**
 * A start request together with the ports allocated for it, so everything that prepares the server (workflows,
 * configurators, the launch spec) sees the same ports, including those start workflows allocate later.
 */
class StartServerInformation(
    val startServerRequest: StartServerRequest,
    val port: Int,
    dynamicPorts: Map<String, Int> = emptyMap(),
) {

    private val allocatedDynamicPorts = AtomicReference(sortedByName(dynamicPorts))

    /**
     * The dynamic ports allocated so far, sorted by name. Ports allocated by start workflows are added while the server
     * is prepared, so read this again instead of keeping an earlier result.
     */
    val dynamicPorts: Map<String, Int>
        get() = allocatedDynamicPorts.get()

    /**
     * The name of the server's group, or of the persistent server: the name of the request's base config.
     */
    val groupOrPersistentServerName: String = startServerRequest.baseConfig().name

    val allocatedPorts: Set<Int>
        get() = buildSet {
            add(port)
            addAll(dynamicPorts.values)
        }

    /**
     * The server's properties as the server, its configurators and its workflows see them: the configured ones
     * without the `dynamic-port:<name>` declarations, plus each dynamic port allocated so far as `dynamic-port-<name>`.
     */
    val resolvedProperties: Map<String, String>
        get() = buildMap {
            val configuredProperties = startServerRequest.baseConfig().propertiesMap
            for ((key, value) in configuredProperties) {
                if (!ServerPortAllocator.isDynamicPortDeclaration(key)) put(key, value)
            }
            for ((name, selectedPort) in dynamicPorts) {
                put(ServerPortAllocator.resolvedPropertyName(name), selectedPort.toString())
            }
        }

    internal fun addDynamicPort(name: String, port: Int) {
        allocatedDynamicPorts.updateAndGet { ports -> sortedByName(ports + (name to port)) }
    }

    private fun sortedByName(ports: Map<String, Int>): Map<String, Int> {
        val sortedEntries = ports.entries.sortedBy { it.key }
        return sortedEntries.associate { it.key to it.value }
    }
}
