package app.simplecloud.serverhost.configurator

import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Setting

@ConfigSerializable
data class ConfigDefaults(
    val url: String? = null,
    @Setting("jar-entry") val jarEntry: String? = null,
)
