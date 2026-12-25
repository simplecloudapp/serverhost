package app.simplecloud.serverhost.configurator

/** A string in configurator data before and after placeholder mapping, at its [path] in the data. */
internal data class MappedStringValue(
    val path: List<String>,
    val sourceValue: String,
    val mappedValue: String,
)
