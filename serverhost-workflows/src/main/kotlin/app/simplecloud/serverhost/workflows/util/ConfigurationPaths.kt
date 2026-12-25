package app.simplecloud.serverhost.workflows.util

import org.spongepowered.configurate.ConfigurationNode

/**
 * Reads dot-separated paths such as `runtime.workflow-store.plugins` in configuration nodes. Templates, conditions,
 * `simplecloud/foreach` items, copy excludes, variables and the workflow store all read paths here, so that a path
 * names the same node everywhere.
 */
object ConfigurationPaths {

    /**
     * The node at the dot-separated [path] below [root], for example `runtime.workflow-store.plugins`. Segments are
     * trimmed and blank ones skipped, so `a..b` and `a. b` name `a.b`, and a blank path names [root] itself.
     */
    fun nodeAt(root: ConfigurationNode, path: String): ConfigurationNode {
        val segments = pathSegments(path)
        return root.node(segments)
    }

    private fun pathSegments(path: String): List<String> {
        val segments = path.split(".").map { segment -> segment.trim() }
        return segments.filter { segment -> segment.isNotEmpty() }
    }

    /**
     * The value at the dot-separated [path] below [configNode] as text, as a template shows it, or null if there is no
     * value. A map or a list is shown with its children.
     */
    internal fun valueAt(configNode: ConfigurationNode, path: String): String? {
        val segments = pathSegments(path)
        val node = configNode.node(segments)
        return when {
            // A path without segments names the whole context, which is no value (and holds the secrets).
            segments.isEmpty() -> null

            node.isNull -> null

            node.isMap -> node.childrenMap().toString()

            node.isList -> node.childrenList().toString()

            else -> node.raw().toString()
        }
    }
}
