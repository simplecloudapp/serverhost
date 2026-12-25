package app.simplecloud.serverhost.runtime.rest.auth

/**
 * What a file browser permission is checked for: a configured root and a path below it, with `/` between the names
 * and nothing to normalize. The file browser derives it from the path it resolved, so that the check is about the
 * file the operation uses; it compares [path] as it is.
 */
data class FileBrowserPermissionTarget(
    val root: String,
    val path: String,
)
