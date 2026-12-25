package app.simplecloud.serverhost.runtime.rest.auth.model

import kotlinx.serialization.Serializable

@Serializable
data class RestApiJwtPermission(
    val resource: String,
    val action: String,
    val resourceId: String? = null,
)
