package app.simplecloud.serverhost.configurator

import kotlin.test.Test
import kotlin.test.assertEquals

class ConfiguratorPlaceholderMapperTest {

    @Test
    fun `replaces every occurrence of each placeholder`() {
        val placeholders = mapOf("port" to "25565", "group" to "Lobby")

        val mapped = ConfiguratorPlaceholderMapper.map("%group%:%port% %port% %unknown%", placeholders, "secret")

        assertEquals("Lobby:25565 25565 %unknown%", mapped)
    }

    @Test
    fun `forwarding secret replaces a mapping of the same name`() {
        val placeholders = mapOf("forwarding-secret" to "from-mappings")

        assertEquals("secret", ConfiguratorPlaceholderMapper.map("%forwarding-secret%", placeholders, "secret"))
    }

    @Test
    fun `replaces placeholders in the order of the mappings`() {
        val nested = mapOf("outer" to "%inner%", "inner" to "value")
        val reversed = mapOf("inner" to "value", "outer" to "%inner%")

        assertEquals("value", ConfiguratorPlaceholderMapper.map("%outer%", nested, "secret"))
        assertEquals("%inner%", ConfiguratorPlaceholderMapper.map("%outer%", reversed, "secret"))
        // The forwarding secret is replaced after the mappings, unless a mapping of its name comes first.
        assertEquals(
            "secret",
            ConfiguratorPlaceholderMapper.map(
                "%outer%",
                mapOf("outer" to "%forwarding-secret%"),
                "secret",
            ),
        )
    }
}
