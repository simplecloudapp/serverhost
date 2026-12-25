package app.simplecloud.serverhost.runtime.network

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Whether [body] is the error the controller's `respondWithError` writes: a JSON object whose `error` is a string.
 * It tells a 404 from the controller apart from one the proxy in front of it answers, for example while no
 * controller replica is ready.
 */
internal fun isControllerErrorJson(body: String): Boolean = try {
    val element = Json.parseToJsonElement(body)
    hasStringError(element)
} catch (_: SerializationException) {
    false
}

private fun hasStringError(element: JsonElement): Boolean {
    val errorMember = when (element) {
        is JsonObject -> element["error"]
        else -> null
    }
    return errorMember is JsonPrimitive && errorMember.isString
}
