package app.simplecloud.serverhost.runtime.rest.auth.model

import kotlinx.serialization.Serializable

@Serializable
data class RestApiJwtOrganization(
    val networkId: String? = null,
    val permissions: List<RestApiJwtPermission> = emptyList(),
)
