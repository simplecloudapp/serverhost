package app.simplecloud.serverhost.runtime.secrets.files

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class SecretFileReferenceStatus {
    @SerialName("resolved")
    RESOLVED,

    @SerialName("drifted")
    DRIFTED,

    @SerialName("unresolved")
    UNRESOLVED,
}
