package app.simplecloud.serverhost.runtime.minecraft.plugins.spigot

import kotlinx.serialization.Serializable

@Serializable
data class SpigetResponse(
    val version: SpigetVersion,
)
