package app.simplecloud.serverhost.runtime.minecraft.plugins

import org.spongepowered.configurate.objectmapping.ConfigSerializable

@ConfigSerializable
data class PluginData(
    val name: String = "",
    val sourceType: String = "",
    val sourceValue: String = "",
    val version: String? = null,
    val required: Boolean = false,
)
