package app.simplecloud.serverhost.runtime.minecraft.plugins.hangar

import kotlinx.serialization.Serializable

@Serializable
data class HangarVersion(
    val name: String,
    val downloads: Map<String, HangarDownload>,
    val createdAt: String,
)
