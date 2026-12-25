package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.auth.FileBrowserPermissionTarget
import java.nio.file.Path

/**
 * A request path resolved once, at the HTTP edge: the file it names and the root that contains it. The permission
 * check and the operation both use it, so permissions are checked for exactly the file the operation uses.
 *
 * A request names a root by its ID or by a path variable such as `{{ cache-dir }}`. Most responses name paths the way
 * the request did: below [requestedRootId], relative to [requestedRootDirectory]. Permissions and listings use the
 * configured [root] instead.
 */
internal class FileBrowserPath(
    val requestedRootId: String,
    val requestedRootDirectory: Path,
    val root: ConfiguredFileBrowserRoot,
    val absolute: Path,
) {

    /** The configured root and the path below it, with `/` between the names, that permissions are granted for. */
    val permissionTarget: FileBrowserPermissionTarget
        get() = FileBrowserPermissionTarget(root.id, root.formatRelativePath(absolute))

    /** Whether this is the directory the request named as its root. */
    val isRequestedRoot: Boolean
        get() = absolute == requestedRootDirectory

    /** [path], a path below the requested root, the way responses that echo the request name it. */
    fun relativeToRequestedRoot(path: Path = absolute): String {
        return formatRelativePath(requestedRootDirectory, path)
    }
}
