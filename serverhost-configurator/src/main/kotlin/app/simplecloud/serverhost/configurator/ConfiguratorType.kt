package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.configurator.format.ConfigFileFormat
import app.simplecloud.serverhost.configurator.format.JsonFormat
import app.simplecloud.serverhost.configurator.format.PropertiesFormat
import app.simplecloud.serverhost.configurator.format.TextFormat
import app.simplecloud.serverhost.configurator.format.TomlFormat
import app.simplecloud.serverhost.configurator.format.YamlFormat

/**
 * The `type` of a configurator operation: the format of the file it writes. Secret bindings store these names, so they
 * must not change.
 */
enum class ConfiguratorType(val format: ConfigFileFormat) {
    YML(YamlFormat),
    PROPERTIES(PropertiesFormat),
    TOML(TomlFormat),
    JSON(JsonFormat),
    TXT(TextFormat),
}
