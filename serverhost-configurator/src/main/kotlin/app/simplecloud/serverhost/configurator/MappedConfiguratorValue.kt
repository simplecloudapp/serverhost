package app.simplecloud.serverhost.configurator

import java.io.File

/**
 * Describes one scalar value before and after configurator placeholder mapping.
 * [configurationPath] identifies the value semantically, independently of
 * formatting or ordering changes made by the target application.
 */
data class MappedConfiguratorValue(
    val file: File,
    val type: ConfiguratorType,
    val configurationPath: List<String>,
    val sourceValue: String,
    val mappedValue: String,
)
