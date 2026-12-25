package app.simplecloud.serverhost.runtime.minecraft.plugins.modrinth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A project version as returned by the Modrinth API, with the fields the serverhost uses.
 */
@Serializable
data class ModrinthVersion(
    val name: String,
    @SerialName("version_number")
    val versionNumber: String,
    val files: List<ModrinthFile>,
    @SerialName("version_type")
    val versionType: String,
    @SerialName("date_published")
    val datePublished: String,
)
