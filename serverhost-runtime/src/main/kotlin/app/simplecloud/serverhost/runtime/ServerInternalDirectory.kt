package app.simplecloud.serverhost.runtime

/**
 * The name of the serverhost's own folder in a server directory, which holds its secret bookkeeping, such as the
 * secret manifest, and during a Docker start the cidfile; in the cache it holds the file browser's staged upload
 * chunks. The file browser hides and refuses the folder by this name, so everything that keeps files there uses it.
 */
internal const val SERVER_INTERNAL_DIRECTORY = ".simplecloud"
