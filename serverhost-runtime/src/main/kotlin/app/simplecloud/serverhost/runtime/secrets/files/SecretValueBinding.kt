package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType

internal data class SecretValueBinding(
    val type: ConfiguratorType,
    val configurationPath: List<String>,
    val templateValue: String,
    val materializedValueSha256: String,
    val secretKeys: List<String>,
) {
    /** Where the binding's value is: its configuration path in the file parsed as [type]. */
    val location: Pair<ConfiguratorType, List<String>>
        get() = type to configurationPath
}

/**
 * The values of [content] by configuration path, read once for each type of [bindings]; null for a type that
 * [content] can't be read as.
 */
internal fun readValuesByType(
    content: String,
    bindings: List<SecretValueBinding>,
): Map<ConfiguratorType, Map<List<String>, String>?> {
    val types = bindings.map(SecretValueBinding::type).distinct()
    return types.associateWith { type -> type.format.readValues(content) }
}
