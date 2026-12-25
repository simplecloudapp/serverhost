package app.simplecloud.serverhost.workflows.repository

import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Path

/**
 * Rewrites the old cache paths in `internal/setup.yml` and `internal/cleanup.yml` as they are read; the files
 * themselves stay as they are. Serverhosts before the cache directories were unified extracted these bundled files
 * with paths below `{{ runtime.templates }}/cache`, and the bundled files are only extracted into a missing workflows
 * directory, never over existing ones, so those copies are still on users' machines.
 */
internal object WorkflowCacheMigration {

    fun migrate(relativePath: Path, node: ConfigurationNode) {
        when (relativePath.normalize()) {
            Path.of("internal", "setup.yml"), Path.of("internal", "cleanup.yml") -> migrateNode(node)
        }
    }

    private fun migrateNode(node: ConfigurationNode) {
        when {
            node.isMap -> migrateChildren(node.childrenMap().values)
            node.isList -> migrateChildren(node.childrenList())
            else -> migrateScalar(node)
        }
    }

    private fun migrateChildren(children: Collection<ConfigurationNode>) {
        for (child in children) {
            migrateNode(child)
        }
    }

    private fun migrateScalar(node: ConfigurationNode) {
        val value = node.rawScalar() as? String ?: return
        val updated = value
            .replace("{{ runtime.templates }}/cache/logs/", "{{ runtime.cache-dir }}/logs/")
            .replace(
                "{{ runtime.templates }}/cache/{{ runtime.name }}",
                "{{ runtime.cache-dir }}/groups/{{ runtime.name }}",
            )
        if (updated != value) {
            node.set(updated)
        }
    }
}
