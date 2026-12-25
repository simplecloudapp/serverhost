package app.simplecloud.serverhost.runtime.rest.auth

import app.simplecloud.serverhost.runtime.rest.auth.model.RestApiJwtPermission

/**
 * Decides what a request's permissions allow in the file browser of the serverhost [serverhostId], whose install
 * directory is the root [installRootId]. A permission counts if its resource is `filebrowser` or `*` and its action
 * the requested one or `*`; its resourceId says where it applies (see [FileBrowserGrant]).
 */
class FileBrowserPermissionChecker(
    private val serverhostId: String,
    private val installRootId: String,
) {

    fun hasPermission(
        permissions: List<RestApiJwtPermission>,
        action: RestApiPermissionAction,
        target: FileBrowserPermissionTarget,
    ): Boolean {
        val grants = grantsFor(permissions, action)
        return grants.any { grant -> grant.covers(target) }
    }

    fun permittedRootIds(
        permissions: List<RestApiJwtPermission>,
        action: RestApiPermissionAction,
        rootIds: List<String>,
    ): Set<String> {
        val grants = grantsFor(permissions, action)
        val permittedRootIds = rootIds.filter { rootId -> anyCoversRoot(grants, rootId) }
        return permittedRootIds.toSet()
    }

    private fun grantsFor(
        permissions: List<RestApiJwtPermission>,
        action: RestApiPermissionAction,
    ): List<FileBrowserGrant> {
        val fileBrowserPermissions = permissions.filter { permission -> allowsFileBrowserAction(permission, action) }
        return fileBrowserPermissions.map { permission -> parseGrant(permission) }
    }

    private fun allowsFileBrowserAction(permission: RestApiJwtPermission, action: RestApiPermissionAction): Boolean {
        val fileBrowserResource = matchesNameOrWildcard(permission.resource, FILE_BROWSER_RESOURCE)
        val permittedAction = matchesNameOrWildcard(permission.action, action.value)
        return fileBrowserResource && permittedAction
    }

    private fun parseGrant(permission: RestApiJwtPermission): FileBrowserGrant {
        return FileBrowserGrant.parse(permission.resourceId, serverhostId, installRootId)
    }

    private fun anyCoversRoot(grants: List<FileBrowserGrant>, rootId: String): Boolean {
        return grants.any { grant -> grant.coversRoot(rootId) }
    }

    private fun matchesNameOrWildcard(actual: String, required: String): Boolean {
        return actual == "*" || actual == required
    }

    private companion object {
        const val FILE_BROWSER_RESOURCE = "filebrowser"
    }
}
