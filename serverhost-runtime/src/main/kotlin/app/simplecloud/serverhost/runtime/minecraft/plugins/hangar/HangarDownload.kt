package app.simplecloud.serverhost.runtime.minecraft.plugins.hangar

import kotlinx.serialization.Serializable

/** One platform's download of a Hangar version: a file on Hangar ([downloadUrl], [fileInfo]) or an [externalUrl]. */
@Serializable
data class HangarDownload(
    val fileInfo: HangarFileInfo? = null,
    val externalUrl: String? = null,
    val downloadUrl: String? = null,
)
