package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

/**
 * What a staging file of the file browser holds until it is moved into place (see
 * [FileBrowserStaging.removeLeftoversAndCreateFile]). Its name starts with [prefix]. Extracting stages into a directory
 * instead ([FileBrowserStaging.removeLeftoversAndCreateDirectory]).
 */
internal enum class StagingFileKind(val prefix: String) {
    UPLOAD(".upload-"),
    COMPRESS(".compress-"),
}
