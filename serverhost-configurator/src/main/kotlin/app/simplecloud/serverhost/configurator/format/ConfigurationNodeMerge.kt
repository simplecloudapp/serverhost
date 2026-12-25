package app.simplecloud.serverhost.configurator.format

import org.spongepowered.configurate.ConfigurationNode

/**
 * Merges a file's existing values into a configurator operation's data, so that the operation changes only the values
 * it names. Unlike configurate's `mergeFrom`, lists of maps are merged entry by entry too: a configurator that sets the
 * port of BungeeCord's first listener must keep that listener's other settings.
 */
internal object ConfigurationNodeMerge {

    /**
     * Adds the values of [existing] that [data] doesn't set to [data]. As in configurate's `mergeFrom`, a value [data]
     * leaves out or sets empty, such as `''` or `[]`, takes the existing value. Maps are merged by key. Where both are
     * lists of maps, they are merged by index, and an existing list's entries past the end of [data]'s list are kept.
     * Any other list in [data] replaces the existing one. Where both hold a value, [data]'s value wins.
     */
    fun mergeExisting(data: ConfigurationNode, existing: ConfigurationNode) {
        when {
            (data.virtual() || data.empty()) && !existing.virtual() -> data.from(existing)
            data.isMap && existing.isMap -> mergeMaps(data, existing)
            isListOfMaps(data) && isListOfMaps(existing) -> mergeLists(data, existing)
        }
    }

    // A list of plain values, such as a server order, is set as a whole: merging it by index would mix both orders. So
    // is a list whose shape changed, so that a configurator can replace a list an older plugin version wrote.
    private fun isListOfMaps(node: ConfigurationNode): Boolean =
        node.isList && node.childrenList().all { entry -> entry.isMap }

    private fun mergeMaps(data: ConfigurationNode, existing: ConfigurationNode) {
        for ((key, existingChild) in existing.childrenMap()) {
            mergeExisting(data.node(key), existingChild)
        }
    }

    private fun mergeLists(data: ConfigurationNode, existing: ConfigurationNode) {
        val dataSize = data.childrenList().size
        for ((index, existingEntry) in existing.childrenList().withIndex()) {
            when {
                index < dataSize -> mergeExisting(data.node(index), existingEntry)
                else -> data.appendListNode().from(existingEntry)
            }
        }
    }
}
