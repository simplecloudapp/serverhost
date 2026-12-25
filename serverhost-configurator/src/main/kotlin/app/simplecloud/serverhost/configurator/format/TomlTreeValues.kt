package app.simplecloud.serverhost.configurator.format

import com.electronwill.nightconfig.core.UnmodifiableConfig

/** Reads the scalar values of a parsed TOML tree by their path; arrays are walked like tables keyed by index. */
internal object TomlTreeValues {

    fun valuesOf(root: UnmodifiableConfig): Map<List<String>, String> = tableValues(root.valueMap(), emptyList())

    /** The scalar values below the [children] of a table at [path]. */
    private fun tableValues(children: Map<String, *>, path: List<String>): Map<List<String>, String> = buildMap {
        for ((key, child) in children) {
            val childPath = path + key
            val childValues = when (child) {
                is UnmodifiableConfig -> tableValues(child.valueMap(), childPath)
                is Map<*, *> -> tableValues(child.mapKeys { (childKey, _) -> childKey.toString() }, childPath)
                is List<*> -> tableValues(indexKeys(child), childPath)
                null -> emptyMap()
                else -> mapOf(childPath to child.toString())
            }
            putAll(childValues)
        }
    }

    private fun indexKeys(list: List<*>): Map<String, *> = list.indices.associate { index ->
        index.toString() to
            list[index]
    }
}
