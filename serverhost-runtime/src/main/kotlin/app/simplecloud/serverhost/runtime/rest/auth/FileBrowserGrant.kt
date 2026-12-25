package app.simplecloud.serverhost.runtime.rest.auth

/**
 * What one file browser permission grants on this serverhost, parsed once from its resourceId (see [parse]).
 *
 * A resourceId has the form `<serverhostId|*>/<rootId|install>/<path>`:
 * - Blank or missing, it grants every root and path.
 * - The first name is this serverhost's ID, or `*` for every serverhost. A permission for another serverhost grants
 *   nothing here.
 * - The second name is the ID of a configured root, or `install` for the root of the serverhost's install directory.
 *   `*` is not accepted for the root, and a resourceId without a root grants nothing.
 * - The rest is a folder below the root, which the permission grants with everything below it; empty means the whole
 *   root. Its names are trimmed, `\` separates names like `/`, and empty and `.` names are dropped. A path with a `..`
 *   name grants nothing.
 */
internal sealed interface FileBrowserGrant {

    /** Whether the grant reaches into the root [rootId], so that the root is listed. */
    fun coversRoot(rootId: String): Boolean

    /** Whether the grant includes [target]. */
    fun covers(target: FileBrowserPermissionTarget): Boolean

    data object Everything : FileBrowserGrant {
        override fun coversRoot(rootId: String): Boolean = true

        override fun covers(target: FileBrowserPermissionTarget): Boolean = true
    }

    data object NoAccess : FileBrowserGrant {
        override fun coversRoot(rootId: String): Boolean = false

        override fun covers(target: FileBrowserPermissionTarget): Boolean = false
    }

    /** The folder [path] below the root [rootId], with `/` between its names; "" is the whole root. */
    data class Folder(val rootId: String, val path: String) : FileBrowserGrant {
        override fun coversRoot(rootId: String): Boolean = this.rootId == rootId

        // The target path is compared as it is, so one that isn't canonical, with an empty, `.` or `..` name, is
        // refused instead of normalized.
        override fun covers(target: FileBrowserPermissionTarget): Boolean {
            val sameRoot = coversRoot(target.root)
            val canonicalTarget = isCanonicalPath(target.path)
            val insideFolder = path.isEmpty() || target.path == path || target.path.startsWith("$path/")
            return sameRoot && canonicalTarget && insideFolder
        }

        private fun isCanonicalPath(targetPath: String): Boolean {
            val names = targetPath.split('/')
            return targetPath.isEmpty() || names.none { name -> name.isEmpty() || name == "." || name == ".." }
        }
    }

    companion object {
        private const val ANY_SERVERHOST = "*"
        private const val INSTALL_ROOT_ALIAS = "install"
        private const val NOT_A_ROOT = "*"

        /** Parses [resourceId] for the serverhost [serverhostId], whose install directory is [installRootId]. */
        fun parse(resourceId: String?, serverhostId: String, installRootId: String): FileBrowserGrant {
            if (resourceId.isNullOrBlank()) {
                return Everything
            }
            val parts = resourceId.split("/", limit = 3)
            val permittedServerhost = parts[0].trim()
            val permittedRoot = parts.getOrNull(1)?.trim()
            val folder = normalizeFolder(parts.getOrNull(2).orEmpty())
            val forThisServerhost = permittedServerhost == serverhostId || permittedServerhost == ANY_SERVERHOST
            return when {
                !forThisServerhost || permittedRoot == null || permittedRoot == NOT_A_ROOT || folder == null -> NoAccess
                permittedRoot == INSTALL_ROOT_ALIAS -> Folder(installRootId, folder)
                else -> Folder(permittedRoot, folder)
            }
        }

        // The folder with `/` between its names, or null if it names `..`.
        private fun normalizeFolder(path: String): String? {
            val slashSeparated = path.replace('\\', '/')
            val trimmedNames = slashSeparated.split('/').map { name -> name.trim() }
            val names = trimmedNames.filter { name -> name.isNotEmpty() && name != "." }
            return when {
                ".." in names -> null
                else -> names.joinToString("/")
            }
        }
    }
}
