package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue
import org.spongepowered.configurate.ConfigurationNode

/** Reads scalar values by path from YAML and JSON and sets them when reserializing YAML. */
internal object ConfigurationNodeValues {

    /** The scalar values below [root] by path, without paths that two keys such as `1` and `'1'` share. */
    fun valuesOf(root: ConfigurationNode): Map<List<String>, String> {
        val values = buildList { collectValues(root, emptyList(), this) }
        val pathCounts = values.groupingBy { (path, _) -> path }.eachCount()
        return values.filter { (path, _) -> pathCounts.getValue(path) == 1 }.toMap()
    }

    /** Sets each of [values] at its path below [root]; in a list, the path's segment is the index. */
    fun setValues(root: ConfigurationNode, values: Map<List<String>, ScalarValue>) {
        for ((path, value) in values) {
            val node = nodeAt(root, path)
            when (value) {
                is ScalarValue.Text -> node.set(value.text)
                is ScalarValue.Integer -> node.set(value.value)
                is ScalarValue.Bool -> node.set(value.value)
                is ScalarValue.Decimal -> node.set(value.value)
            }
        }
    }

    private fun collectValues(
        node: ConfigurationNode,
        path: List<String>,
        values: MutableList<Pair<List<String>, String>>,
    ) {
        when {
            node.isMap -> {
                for ((key, child) in node.childrenMap()) {
                    collectValues(child, path + key.toString(), values)
                }
            }

            node.isList -> {
                for ((index, child) in node.childrenList().withIndex()) {
                    collectValues(child, path + index.toString(), values)
                }
            }

            !node.isNull -> values.add(path to node.raw().toString())
        }
    }

    private fun nodeAt(root: ConfigurationNode, path: List<String>): ConfigurationNode =
        path.fold(root) { node, segment -> childAt(node, segment) }

    private fun childAt(node: ConfigurationNode, segment: String): ConfigurationNode = when {
        node.isList -> node.node(segment.toInt())
        else -> node.node(segment)
    }
}
