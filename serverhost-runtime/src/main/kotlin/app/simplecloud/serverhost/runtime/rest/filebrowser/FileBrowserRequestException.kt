package app.simplecloud.serverhost.runtime.rest.filebrowser

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileReference
import io.ktor.http.HttpStatusCode

/**
 * A refused file browser request about a secret-managed file. It carries the file's [secretReferences], so that the
 * error response can tell the editor which secrets the file holds without showing their values.
 */
internal class FileBrowserRequestException(
    message: String,
    status: HttpStatusCode,
    val secretReferences: List<SecretFileReference>,
) : RestApiRequestException(message, status)
