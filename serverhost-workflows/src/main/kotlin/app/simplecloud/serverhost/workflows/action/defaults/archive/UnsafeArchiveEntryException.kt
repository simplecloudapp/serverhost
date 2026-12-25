package app.simplecloud.serverhost.workflows.action.defaults.archive

import java.io.IOException

/**
 * Thrown by [DecompressAction] for an archive entry whose path leads outside the destination directory. It exists so
 * that the action can fail the step with the entry's name, apart from other I/O errors.
 */
internal class UnsafeArchiveEntryException(message: String) : IOException(message)
