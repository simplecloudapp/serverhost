package app.simplecloud.serverhost.runtime.server.deployment.port

import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.deployment.StartServerInformation
import build.buf.gen.simplecloud.controller.v2.StartServerRequest

/**
 * Allocates one server's ports from the [portFinder] of all servers, for [owner]: its primary port, the dynamic ports
 * its properties declare and those its start workflows require. It exists apart from [PortFinder] because only it
 * knows how a server's properties declare ports. A failed allocation releases the ports it allocated before failing.
 *
 * @param defaultPortRange where the primary port is allocated when the properties declare no `start-port`
 */
internal class ServerPortAllocator(
    private val defaultPortRange: IntRange,
    private val portFinder: PortFinder,
    private val owner: String,
) {

    @Suppress("TooGenericExceptionCaught") // whatever fails, the primary port is released again
    fun allocate(request: StartServerRequest): StartServerInformation {
        val properties = request.baseConfig().propertiesMap
        val declaredPrimaryPortRange = declaredPortRange(properties[START_PORT_PROPERTY], START_PORT_PROPERTY)
        val primaryPortRange = declaredPrimaryPortRange ?: defaultPortRange
        val primaryPort = portFinder.findAvailablePort(primaryPortRange, owner)

        val declarations = properties.filterKeys(::isDynamicPortDeclaration)
        val dynamicPorts = try {
            allocateDeclaredPorts(declarations)
        } catch (exception: Exception) {
            portFinder.releasePort(primaryPort, owner)
            throw exception
        }
        return StartServerInformation(request, primaryPort, dynamicPorts)
    }

    /**
     * Allocates the [requirements] (port name to the port to start searching at, unless a property declares one) that
     * [information] doesn't have yet and adds them to it, all or none. Returns all dynamic ports of [information].
     */
    @Synchronized
    fun allocateRequiredDynamicPorts(
        information: StartServerInformation,
        requirements: Map<String, Int>,
    ): Map<String, Int> {
        val missingRequirements = requirements.filterKeys { name -> name !in information.dynamicPorts }
        val allocatedPorts = allocateRequiredPorts(information, missingRequirements)
        for ((name, port) in allocatedPorts) {
            information.addDynamicPort(name, port)
        }
        return information.dynamicPorts
    }

    // In the order of their names; if one fails, the ones allocated before it are released.
    @Suppress("TooGenericExceptionCaught") // whatever fails, the ports allocated so far are released
    private fun allocateDeclaredPorts(declarations: Map<String, String>): Map<String, Int> = buildMap {
        val sortedDeclarations = declarations.entries.sortedBy { it.key }
        try {
            for ((propertyKey, startPort) in sortedDeclarations) {
                val name = propertyKey.removePrefix(DYNAMIC_PORT_DECLARATION_PREFIX)
                require(DYNAMIC_PORT_NAME.matches(name)) {
                    "Invalid dynamic port property '$propertyKey': names must use lowercase kebab-case"
                }
                val declaredRange = portRange(startPort, propertyKey)
                val port = portFinder.findAvailablePort(declaredRange, owner)
                put(name, port)
            }
        } catch (exception: Exception) {
            portFinder.releasePorts(values, owner)
            throw exception
        }
    }

    // In the order of their names; if one fails, the ones allocated before it are released.
    @Suppress("TooGenericExceptionCaught") // whatever fails, the ports allocated so far are released
    private fun allocateRequiredPorts(
        information: StartServerInformation,
        requirements: Map<String, Int>,
    ): Map<String, Int> = buildMap {
        val sortedRequirements = requirements.entries.sortedBy { it.key }
        try {
            for ((name, defaultStartPort) in sortedRequirements) {
                val port = allocateRequiredPort(information, name, defaultStartPort)
                put(name, port)
            }
        } catch (exception: Exception) {
            portFinder.releasePorts(values, owner)
            throw exception
        }
    }

    private fun allocateRequiredPort(information: StartServerInformation, name: String, defaultStartPort: Int): Int {
        require(DYNAMIC_PORT_NAME.matches(name)) {
            "Invalid dynamic port requirement '$name': names must use lowercase kebab-case"
        }

        val propertyKey = "$DYNAMIC_PORT_DECLARATION_PREFIX$name"
        val properties = information.startServerRequest.baseConfig().propertiesMap
        val declaredStartPort = properties[propertyKey]
        val declaredRange = declaredPortRange(declaredStartPort, propertyKey)
        val portRange = declaredRange ?: portRange(defaultStartPort, "Dynamic port requirement '$name'")
        return portFinder.findAvailablePort(portRange, owner)
    }

    private fun declaredPortRange(value: String?, propertyKey: String): IntRange? = when (value) {
        null -> null
        else -> portRange(value, propertyKey)
    }

    private fun portRange(value: String, propertyKey: String): IntRange {
        val startPort = value.toIntOrNull()
            ?: throw IllegalArgumentException("Property '$propertyKey' must contain a valid port number")
        return portRange(startPort, "Property '$propertyKey'")
    }

    private fun portRange(startPort: Int, source: String): IntRange {
        require(startPort in VALID_PORTS) {
            "$source must be between ${VALID_PORTS.first} and ${VALID_PORTS.last}"
        }
        return startPort..minOf(startPort + PORT_SEARCH_DISTANCE, VALID_PORTS.last)
    }

    companion object {
        /**
         * Base configuration declares a port as `dynamic-port:<name>`. Once allocated, the selected
         * value is exposed to the deployment as `dynamic-port-<name>`.
         */
        const val DYNAMIC_PORT_DECLARATION_PREFIX = "dynamic-port:"
        const val DYNAMIC_PORT_RESOLVED_PREFIX = "dynamic-port-"

        private const val START_PORT_PROPERTY = "start-port"
        private const val PORT_SEARCH_DISTANCE = 100
        private val DYNAMIC_PORT_NAME = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

        fun resolvedPropertyName(name: String): String = "$DYNAMIC_PORT_RESOLVED_PREFIX$name"

        fun isDynamicPortDeclaration(propertyKey: String): Boolean =
            propertyKey.startsWith(DYNAMIC_PORT_DECLARATION_PREFIX)
    }
}
