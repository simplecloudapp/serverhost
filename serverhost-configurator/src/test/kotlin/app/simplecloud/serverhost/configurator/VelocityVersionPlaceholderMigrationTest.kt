package app.simplecloud.serverhost.configurator

import org.spongepowered.configurate.CommentedConfigurationNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class VelocityVersionPlaceholderMigrationTest {

    @Test
    fun `retires the version placeholder and adds the Velocity defaults`() {
        for (placeholder in listOf("%velocity-config-version%", "{{ configurator.velocity-config-version }}", "{{configurator.velocity-config-version}}")) {
            val entry = entry(ConfiguratorType.TOML, placeholder)

            val migrated = VelocityVersionPlaceholderMigration.migrate(entry)

            assertEquals(listOf("bind"), migrated.data.childrenMap().keys.map { it.toString() }, placeholder)
            assertEquals(
                ConfigDefaults(
                    url = "https://raw.githubusercontent.com/PaperMC/Velocity/HEAD/proxy/src/main/resources/default-velocity.toml",
                    jarEntry = "default-velocity.toml",
                ),
                migrated.defaults,
            )
            assertEquals(placeholder, entry.data.node("config-version").string, "the original entry is not changed")
        }
    }

    @Test
    fun `keeps defaults that are already configured`() {
        val defaults = ConfigDefaults(url = "https://example.invalid/velocity.toml")
        val entry = entry(ConfiguratorType.TOML, "%velocity-config-version%").copy(defaults = defaults)

        assertEquals(defaults, VelocityVersionPlaceholderMigration.migrate(entry).defaults)
    }

    @Test
    fun `leaves other entries unchanged`() {
        for (entry in listOf(
            entry(ConfiguratorType.YML, "%velocity-config-version%"),
            entry(ConfiguratorType.TOML, "2.7"),
            entry(ConfiguratorType.TOML, null),
        )) {
            assertSame(entry, VelocityVersionPlaceholderMigration.migrate(entry))
        }
    }

    private fun entry(type: ConfiguratorType, version: String?): ConfigEntry {
        val data = CommentedConfigurationNode.root()
        data.node("config-version").set(version)
        data.node("bind").set("0.0.0.0:25565")
        return ConfigEntry(type = type, path = "velocity.toml", data = data)
    }
}
