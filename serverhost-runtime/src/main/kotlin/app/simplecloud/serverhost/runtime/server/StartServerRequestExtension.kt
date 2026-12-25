package app.simplecloud.serverhost.runtime.server

import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginData
import app.simplecloud.serverhost.runtime.server.deployment.StartServerInformation
import app.simplecloud.serverhost.runtime.server.deployment.port.ServerPortAllocator
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.ServerType
import build.buf.gen.simplecloud.controller.v2.SourceType
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Path

fun StartServerRequest.toConfigurationNode(cachePath: Path): ConfigurationNode {
    val configurationNode = BasicConfigurationNode.root()

    val baseConfig = this.baseConfig()

    val name = baseConfig.name

    configurationNode.node("name").set(name)
    configurationNode.node("nice-id").set(niceId)
    configurationNode.node("type").set(nameServerType(baseConfig.type))
    configurationNode.node("persistent").set(this.hasPersistentServer())
    configurationNode.node("server-id").set(serverId)
    configurationNode.node("numerical-id").set(this.numericalId)
    val plugins = baseConfig.pluginsList.map {
        PluginData(
            name = it.name,
            sourceType = it.sourceType,
            sourceValue = it.sourceValue,
            version = when {
                it.hasVersion() -> it.version
                else -> null
            },
            required = it.required,
        )
    }
    configurationNode.node("plugins").setList(PluginData::class.java, plugins)
    configurationNode.node("cache-dir").set(cachePath.toString())

    configurationNode.node("workflows", "when", "start")
        .setList(String::class.java, baseConfig.workflows.`when`.startList)
    configurationNode.node("workflows", "when", "stop")
        .setList(String::class.java, baseConfig.workflows.`when`.stopList)

    configurationNode.node("tags").setList(String::class.java, baseConfig.tagsList)
    for ((key, value) in baseConfig.propertiesMap) {
        configurationNode.node("properties", key).set(value)
    }

    if (baseConfig.hasSourceConfig()) {
        when (baseConfig.sourceConfig.sourceType) {
            SourceType.SOURCE_TYPE_BLUEPRINT -> {
                val blueprintConfig = baseConfig.sourceConfig.blueprint
                configurationNode.node("blueprint-name").set(blueprintConfig.name)
                configurationNode.node("configurator").set(blueprintConfig.configurator)
                configurationNode.node("minecraft-version").set(blueprintConfig.minecraftVersion)
                configurationNode.node("server-url").set(blueprintConfig.serverUrl)
                configurationNode.node("software").set(blueprintConfig.serverSoftware.lowercase())
                configurationNode.node("software-version").set(blueprintConfig.softwareVersion)
                configurationNode.node("runtime-type").set(blueprintConfig.runtime.type.toString().lowercase())
            }

            SourceType.SOURCE_TYPE_IMAGE -> {
                configurationNode.node("software").set(baseConfig.sourceConfig.image.image)
            }

            SourceType.SOURCE_TYPE_UNSPECIFIED,
            SourceType.UNRECOGNIZED,
            -> throw IllegalArgumentException("Invalid source type")
        }
    }

    return configurationNode
}

fun StartServerInformation.toConfigurationNode(cachePath: Path): ConfigurationNode {
    val configurationNode = startServerRequest.toConfigurationNode(cachePath)
    configurationNode.node("port").set(port)
    val baseConfig = startServerRequest.baseConfig()
    configurationNode.node("min-memory").set(baseConfig.minMemory)
    configurationNode.node("max-memory").set(baseConfig.maxMemory)
    configurationNode.node("max-players").set(baseConfig.maxPlayers)

    // The resolved properties replace the configured ones, which still hold the dynamic port declarations.
    val propertiesNode = configurationNode.node("properties")
    propertiesNode.set(null)
    for ((key, value) in resolvedProperties) {
        propertiesNode.node(key).set(value)
    }
    for ((name, selectedPort) in dynamicPorts) {
        configurationNode.node("dynamic-ports", name).set(selectedPort)
        // As a number, as ConfiguratorAction records the ports start workflows allocate.
        propertiesNode.node(ServerPortAllocator.resolvedPropertyName(name)).set(selectedPort)
    }
    return configurationNode
}

// The server type as workflows read it.
private fun nameServerType(type: ServerType): String = when (type) {
    ServerType.SERVER_TYPE_PROXY -> "proxy"
    ServerType.SERVER_TYPE_SERVER -> "server"
    ServerType.SERVER_TYPE_UNSPECIFIED, ServerType.UNRECOGNIZED -> "unknown"
}

/**
 * The name the server has on this serverhost: `<group>-<numerical ID>`, or just the name for a persistent server. It
 * names the server's screen/tmux session or Docker container and, for servers of a group, its server directory.
 */
val StartServerRequest.niceId: String
    get() {
        val name = baseConfig().name
        return when {
            hasPersistentServer() -> name
            else -> "$name-$numericalId"
        }
    }

fun StartServerRequest.baseConfig(): BaseServerConfig {
    return when {
        this.hasServerGroup() -> this.serverGroup.baseConfig
        else -> this.persistentServer.baseConfig
    }
}
