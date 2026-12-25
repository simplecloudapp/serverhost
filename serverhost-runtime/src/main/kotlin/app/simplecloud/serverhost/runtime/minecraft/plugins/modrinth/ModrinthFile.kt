package app.simplecloud.serverhost.runtime.minecraft.plugins.modrinth

import kotlinx.serialization.Serializable

@Serializable
data class ModrinthFile(
    val url: String,
    val filename: String,
    val primary: Boolean,
)
