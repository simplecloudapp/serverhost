package app.simplecloud.serverhost.runtime.rest.controller.model

import com.google.gson.annotations.SerializedName

data class VerifyServerhostRequest(
    @SerializedName("serverhost_id")
    val serverhostId: String,
)
