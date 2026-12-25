package app.simplecloud.serverhost.runtime.minecraft.plugins

import kotlin.test.Test
import kotlin.test.assertEquals

class VersionedPluginFilenameTest {

    @Test
    fun `adds the version before the jar extension`() {
        assertEquals(
            "Plugin-1.2.3.jar",
            versionedPluginFilename("Plugin.jar", "1.2.3"),
        )
    }

    @Test
    fun `does not duplicate version when filename already includes it`() {
        assertEquals(
            "Plugin-1.2.3.jar",
            versionedPluginFilename("Plugin-1.2.3.jar", "1.2.3"),
        )
    }

    @Test
    fun `replaces path separators in the version`() {
        assertEquals(
            "Plugin-1.2.3-beta.jar",
            versionedPluginFilename("Plugin.jar", "1.2.3/beta"),
        )
    }

    @Test
    fun `keeps original filename when version is blank`() {
        assertEquals(
            "Plugin.jar",
            versionedPluginFilename("Plugin.jar", " "),
        )
    }

    @Test
    fun `keeps original filename for non jar files`() {
        assertEquals(
            "Plugin.zip",
            versionedPluginFilename("Plugin.zip", "1.2.3"),
        )
    }

    @Test
    fun `only treats the version as present when it is a separate token`() {
        assertEquals(
            "Plugin1.2.3-1.2.3.jar",
            versionedPluginFilename("Plugin1.2.3.jar", "1.2.3"),
        )
        assertEquals(
            "Plugin-1.2.30-1.2.3.jar",
            versionedPluginFilename("Plugin-1.2.30.jar", "1.2.3"),
        )
    }

    @Test
    fun `finds the version token after a non token occurrence`() {
        assertEquals(
            "Plugin-1.2.30_1.2.3.jar",
            versionedPluginFilename("Plugin-1.2.30_1.2.3.jar", "1.2.3"),
        )
    }

    @Test
    fun `matches the version token case insensitively`() {
        assertEquals(
            "Plugin-V2.jar",
            versionedPluginFilename("Plugin-V2.jar", "v2"),
        )
    }

    @Test
    fun `finds a version token that overlaps an earlier non token occurrence`() {
        assertEquals(
            "Plugin1.1.1.jar",
            versionedPluginFilename("Plugin1.1.1.jar", "1.1"),
        )
    }

    @Test
    fun `finds the version token at the start of the name`() {
        assertEquals(
            "1.2.3-Plugin.jar",
            versionedPluginFilename("1.2.3-Plugin.jar", "1.2.3"),
        )
    }

    @Test
    fun `adds a version longer than the name`() {
        assertEquals("P-1.2.3.jar", versionedPluginFilename("P.jar", "1.2.3"))
        assertEquals("-1.2.3.jar", versionedPluginFilename(".jar", "1.2.3"))
    }
}
