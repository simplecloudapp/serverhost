package app.simplecloud.serverhost.runtime.rest.filebrowser.model

import kotlinx.serialization.Serializable

@Serializable
enum class FileBrowserEntryType {
    FILE,
    DIRECTORY,
}
