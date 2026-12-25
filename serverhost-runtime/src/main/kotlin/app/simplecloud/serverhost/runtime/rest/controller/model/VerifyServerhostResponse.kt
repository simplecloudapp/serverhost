package app.simplecloud.serverhost.runtime.rest.controller.model

import com.google.gson.annotations.SerializedName

data class VerifyServerhostResponse(
    @SerializedName("network_id")
    val networkId: String? = null,
    @SerializedName("serverhost_id")
    val serverhostId: String? = null,
    @SerializedName("valid")
    val valid: Boolean? = null,
)
