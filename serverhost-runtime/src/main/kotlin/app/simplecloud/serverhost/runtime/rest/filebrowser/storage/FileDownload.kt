package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import java.nio.channels.FileChannel

/** What the download route sends for a file; a secret-managed file is only ever sent with its placeholders. */
internal sealed interface FileDownload {

    /** The name the file is downloaded under. */
    val fileName: String

    /**
     * A file without managed secrets, opened while the secret read lock was held. A materialization replaces a file
     * with a new one instead of writing into it, so the open [channel] keeps the content that was checked. The route
     * closes it.
     */
    class OpenFile(override val fileName: String, val channel: FileChannel) : FileDownload

    /** A secret-managed file as the editor shows it: its secrets as placeholders. */
    class PlaceholderText(override val fileName: String, val content: String) : FileDownload
}
