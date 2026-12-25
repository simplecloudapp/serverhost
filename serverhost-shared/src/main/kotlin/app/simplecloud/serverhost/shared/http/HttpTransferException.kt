package app.simplecloud.serverhost.shared.http

import java.io.IOException

/**
 * An HTTP request failed or was refused by the [HttpPolicy].
 */
class HttpTransferException(message: String, cause: Throwable? = null) : IOException(message, cause)
