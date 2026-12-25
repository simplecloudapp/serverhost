package app.simplecloud.serverhost.runtime.rest.auth

import app.simplecloud.serverhost.runtime.rest.auth.model.RestApiJwtPermission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileBrowserPermissionCheckerTest {

    private val checker = FileBrowserPermissionChecker(
        serverhostId = "serverhost-1",
        installRootId = "install-root",
    )

    @Test
    fun `install scoped permission only matches install root`() {
        val permissions = listOf(
            RestApiJwtPermission(
                resource = "filebrowser",
                action = "read",
                resourceId = "serverhost-1/install/running",
            ),
        )

        assertTrue(
            checker.hasPermission(
                permissions,
                RestApiPermissionAction.READ,
                FileBrowserPermissionTarget("install-root", "running/lobby"),
            ),
        )
        assertFalse(
            checker.hasPermission(
                permissions,
                RestApiPermissionAction.READ,
                FileBrowserPermissionTarget("other-root", "running/lobby"),
            ),
        )
    }

    @Test
    fun `wildcard root scoped permission does not match configured roots`() {
        val permissions = listOf(
            RestApiJwtPermission(
                resource = "filebrowser",
                action = "read",
                resourceId = "serverhost-1/*/running",
            ),
        )

        assertFalse(
            checker.hasPermission(
                permissions,
                RestApiPermissionAction.READ,
                FileBrowserPermissionTarget("install-root", "running/lobby"),
            ),
        )
        assertFalse(
            checker.hasPermission(
                permissions,
                RestApiPermissionAction.READ,
                FileBrowserPermissionTarget("other-root", "running/lobby"),
            ),
        )
        assertEquals(
            emptySet(),
            checker.permittedRootIds(
                permissions,
                RestApiPermissionAction.READ,
                listOf("install-root", "other-root"),
            ),
        )
    }

    @Test
    fun `parent segments do not escape granted folder`() {
        val permissions = listOf(
            RestApiJwtPermission(
                resource = "filebrowser",
                action = "read",
                resourceId = "serverhost-1/install/running/plugins",
            ),
        )

        assertFalse(
            checker.hasPermission(
                permissions,
                RestApiPermissionAction.READ,
                FileBrowserPermissionTarget("install-root", "running/plugins/../../secret.txt"),
            ),
        )
        assertFalse(
            checker.hasPermission(
                permissions,
                RestApiPermissionAction.READ,
                FileBrowserPermissionTarget("install-root", "running/plugins/../plugins/config.yml"),
            ),
        )
    }

    @Test
    fun `granted folder matches the canonical target path exactly`() {
        val permissions = listOf(
            RestApiJwtPermission(
                resource = "filebrowser",
                action = "read",
                resourceId = "serverhost-1/install/ running\\./plugins/ ",
            ),
        )

        fun canRead(path: String): Boolean = checker.hasPermission(
            permissions,
            RestApiPermissionAction.READ,
            FileBrowserPermissionTarget("install-root", path),
        )

        assertTrue(canRead("running/plugins"))
        assertTrue(canRead("running/plugins/config.yml"))
        assertFalse(canRead("running /plugins/config.yml"))
        assertFalse(canRead("running\\plugins\\config.yml"))
        assertFalse(canRead("/running/plugins/config.yml"))
        assertFalse(canRead("running/plugins-old/config.yml"))
        assertFalse(canRead("running"))
        assertFalse(canRead(""))
    }

    @Test
    fun `permitted roots only include roots with readable grants`() {
        val scopedPermissions = listOf(
            RestApiJwtPermission(
                resource = "filebrowser",
                action = "read",
                resourceId = "serverhost-1/install/running",
            ),
        )
        val globalPermissions = listOf(
            RestApiJwtPermission(
                resource = "filebrowser",
                action = "read",
            ),
        )

        assertEquals(
            setOf("install-root"),
            checker.permittedRootIds(
                scopedPermissions,
                RestApiPermissionAction.READ,
                listOf("install-root", "other-root"),
            ),
        )
        assertEquals(
            setOf("install-root", "other-root"),
            checker.permittedRootIds(
                globalPermissions,
                RestApiPermissionAction.READ,
                listOf("install-root", "other-root"),
            ),
        )
    }

    @Test
    fun `a permission applies to the serverhost it names or to every serverhost with a star`() {
        val target = FileBrowserPermissionTarget("install-root", "running/lobby")

        assertTrue(
            checker.hasPermission(listOf(readGrant("serverhost-1/install")), RestApiPermissionAction.READ, target),
        )
        assertTrue(checker.hasPermission(listOf(readGrant("*/install")), RestApiPermissionAction.READ, target))
        assertFalse(
            checker.hasPermission(listOf(readGrant("serverhost-2/install")), RestApiPermissionAction.READ, target),
        )
        assertFalse(checker.hasPermission(listOf(readGrant("serverhost-1")), RestApiPermissionAction.READ, target))
    }

    @Test
    fun `a permission for another action or resource grants nothing`() {
        val target = FileBrowserPermissionTarget("install-root", "running/lobby")
        val writeOnly = RestApiJwtPermission(resource = "filebrowser", action = "write")
        val otherResource = RestApiJwtPermission(resource = "servers", action = "read")
        val everything = RestApiJwtPermission(resource = "*", action = "*")

        assertFalse(checker.hasPermission(listOf(writeOnly, otherResource), RestApiPermissionAction.READ, target))
        assertTrue(checker.hasPermission(listOf(everything), RestApiPermissionAction.READ, target))
    }

    @Test
    fun `a granted folder with a parent name grants nothing, not even its root`() {
        val permissions = listOf(readGrant("serverhost-1/install/running/../secrets"))

        val canRead = checker.hasPermission(
            permissions,
            RestApiPermissionAction.READ,
            FileBrowserPermissionTarget("install-root", "secrets"),
        )
        val roots = checker.permittedRootIds(permissions, RestApiPermissionAction.READ, listOf("install-root"))

        assertFalse(canRead)
        assertEquals(emptySet(), roots)
    }

    private fun readGrant(resourceId: String): RestApiJwtPermission =
        RestApiJwtPermission(resource = "filebrowser", action = "read", resourceId = resourceId)
}
