package app.simplecloud.serverhost.runtime.server.deployment.port

import org.spongepowered.configurate.ConfigurationNode

internal fun ConfigurationNode.readDynamicPorts(): Map<String, Int> = buildMap {
    for ((name, portNode) in node("dynamic-ports").childrenMap()) {
        put(name.toString(), portNode.int)
    }
}

internal fun ConfigurationNode.readAllocatedPorts(): List<Int> {
    require(hasChild("port")) { "Missing primary port in deployment config" }
    val primaryPort = node("port").int
    val dynamicPorts = readDynamicPorts().values
    val ports = listOf(primaryPort) + dynamicPorts
    require(ports.all { it in VALID_PORTS }) {
        "Deployment ports must be between ${VALID_PORTS.first} and ${VALID_PORTS.last}"
    }
    return ports
}
