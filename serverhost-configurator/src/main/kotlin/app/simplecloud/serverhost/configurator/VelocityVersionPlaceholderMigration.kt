package app.simplecloud.serverhost.configurator

/**
 * Migrates the TOML operations of older Velocity configurators, which set `config-version` to a placeholder: the
 * placeholder is dropped, and a missing file starts from Velocity's complete defaults unless the operation names its
 * own.
 */
object VelocityVersionPlaceholderMigration {

    private const val DEFAULT_CONFIG_URL =
        "https://raw.githubusercontent.com/PaperMC/Velocity/HEAD/proxy/src/main/resources/default-velocity.toml"

    private val versionPlaceholder = Regex("\\{\\{\\s*configurator\\.velocity-config-version\\s*}}")

    fun migrate(entry: ConfigEntry): ConfigEntry {
        return when {
            hasVersionPlaceholder(entry) -> retireVersionPlaceholder(entry)
            else -> entry
        }
    }

    private fun hasVersionPlaceholder(entry: ConfigEntry): Boolean {
        val version = entry.data.node("config-version").string
        return entry.type == ConfiguratorType.TOML &&
            version != null &&
            (version == "%velocity-config-version%" || versionPlaceholder.matches(version))
    }

    // Installed configurators are kept across updates. Retire their version
    // placeholder and initialize missing files from the complete defaults.
    private fun retireVersionPlaceholder(entry: ConfigEntry): ConfigEntry {
        val data = entry.data.copy()
        data.removeChild("config-version")
        return entry.copy(
            data = data,
            defaults = entry.defaults ?: ConfigDefaults(
                jarEntry = "default-velocity.toml",
                url = DEFAULT_CONFIG_URL,
            ),
        )
    }
}
