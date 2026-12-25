package app.simplecloud.serverhost.runtime.minecraft.plugins.hangar

import kotlinx.serialization.Serializable

@Serializable
data class HangarVersionsResponse(
    val result: List<HangarVersion>,
)
