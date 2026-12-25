package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.RoutingContext

// The OpenAPI inference of the Ktor plugin follows a route's call into these helpers to find the parameter names, and
// fails to compile when a helper passes its name on to another helper. So each one reads the parameter itself and is
// called with a literal name.

internal fun queryParameter(context: RoutingContext, name: String): String? {
    return context.call.request.queryParameters[name]
}

internal fun requireQueryParameter(context: RoutingContext, name: String): String {
    val value = context.call.request.queryParameters[name]
    if (value.isNullOrBlank()) {
        throw RestApiRequestException("$name query parameter is required", HttpStatusCode.BadRequest)
    }
    return value
}

internal fun requireLongQueryParameter(context: RoutingContext, name: String): Long {
    val value = context.call.request.queryParameters[name]
    if (value.isNullOrBlank()) {
        throw RestApiRequestException("$name query parameter is required", HttpStatusCode.BadRequest)
    }
    return value.toLongOrNull()
        ?: throw RestApiRequestException("$name query parameter must be a number", HttpStatusCode.BadRequest)
}

/** The number in query parameter [name], or null without one. The operation checks its range. */
internal fun optionalIntQueryParameter(context: RoutingContext, name: String): Int? {
    val value = context.call.request.queryParameters[name].orEmpty().trim()
    if (value.isEmpty()) {
        return null
    }
    return value.toIntOrNull()
        ?: throw RestApiRequestException("$name query parameter must be a number", HttpStatusCode.BadRequest)
}

internal fun requirePathParameter(context: RoutingContext, name: String): String {
    return context.call.parameters[name]
        ?: throw RestApiRequestException("$name path parameter is required", HttpStatusCode.BadRequest)
}
