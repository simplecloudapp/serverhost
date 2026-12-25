package app.simplecloud.serverhost.runtime.rest.auth.model

import kotlinx.serialization.Serializable

@Serializable
data class RestApiJwtClaims(
    val organizations: List<RestApiJwtOrganization> = emptyList(),
)
