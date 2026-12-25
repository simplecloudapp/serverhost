package app.simplecloud.serverhost.runtime.rest

import io.ktor.http.HttpStatusCode

/**
 * A request the REST API refuses, with the [status] and message the client gets. It exists so that code below the
 * routes can end a request with a client error; the file browser's request wrapper turns it into the response.
 */
open class RestApiRequestException(
    message: String,
    val status: HttpStatusCode,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
