package app.simplecloud.serverhost.configurator

import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Setting

@ConfigSerializable
data class ConfiguratorRequirements(
    @Setting("dynamic-ports")
    val dynamicPorts: Map<String, Int> = emptyMap(),
)
