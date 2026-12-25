package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.ConfigurationPaths
import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.FileSystems
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.Paths

/**
 * The entries of the `exclude` parameter of [CopyAction]: glob patterns, matched against a path relative to the source
 * root, and paths, each excluding itself and everything below it. It exists so that the copy asks one question,
 * [isExcluded], whichever kind of entry matches.
 */
internal class CopyExcludeRules private constructor(
    private val globs: List<PathMatcher>,
    private val excludedPaths: List<Path>,
) {

    /** How many rules there are. */
    val size: Int
        get() = globs.size + excludedPaths.size

    /** Whether [sourcePath], below [sourceRoot] or the root itself, is excluded. */
    fun isExcluded(sourceRoot: Path, sourcePath: Path): Boolean {
        val normalizedRoot = sourceRoot.toAbsolutePath().normalize()
        val normalizedSourcePath = sourcePath.toAbsolutePath().normalize()
        val relativeSourcePath = when {
            normalizedRoot == normalizedSourcePath -> normalizedSourcePath.fileName ?: normalizedSourcePath
            else -> normalizedRoot.relativize(normalizedSourcePath)
        }
        val matchesGlob = globs.any { glob -> glob.matches(relativeSourcePath) }
        val belowExcludedPath = excludedPaths.any { excludedPath -> normalizedSourcePath.startsWith(excludedPath) }
        return matchesGlob || belowExcludedPath
    }

    companion object {
        private val logger = LogManager.getLogger(CopyExcludeRules::class.java)

        /**
         * The rules of the `exclude` parameter: a list of paths or patterns (each translated), or a single expression.
         * An entry that is neither a valid glob nor a valid path is logged and skipped.
         */
        fun resolve(excludeNode: ConfigurationNode, context: WorkflowContext): CopyExcludeRules {
            val patterns = resolvePatterns(excludeNode, context.getContextNode())
            if (patterns.isEmpty()) {
                return CopyExcludeRules(emptyList(), emptyList())
            }
            logger.info("Resolved exclude patterns: {}", patterns)

            val globPatterns = patterns.filter { pattern -> containsGlobPattern(pattern) }
            val pathPatterns = patterns.filterNot { pattern -> containsGlobPattern(pattern) }
            val globs = globPatterns.mapNotNull { pattern -> createGlob(pattern) }
            val excludedPaths = pathPatterns.mapNotNull { pattern -> createExcludedPath(pattern) }
            return CopyExcludeRules(globs, excludedPaths)
        }

        /** The trimmed, non-blank patterns of [excludeNode]; none if it is neither a list nor a single expression. */
        private fun resolvePatterns(excludeNode: ConfigurationNode, contextNode: ConfigurationNode): List<String> {
            val expression = excludeNode.string
            val rawPatterns = when {
                excludeNode.isList -> translateListEntries(excludeNode, contextNode)
                expression == null -> emptyList()
                else -> resolveExpression(expression, contextNode)
            }
            val trimmedPatterns = rawPatterns.map { pattern -> pattern.trim() }
            return trimmedPatterns.filter { pattern -> pattern.isNotEmpty() }
        }

        // For example ["{{ runtime.server-dir }}/logs", "{{ runtime.server-dir }}/plugins"].
        private fun translateListEntries(excludeNode: ConfigurationNode, contextNode: ConfigurationNode): List<String> {
            val translated = ConfigurationUtils.translateNode(excludeNode, contextNode)
            return translated.childrenList().mapNotNull { entry -> entry.string }
        }

        /**
         * A single expression: if it is one template that names a list of paths (e.g.
         * "{{ runtime.workflow-store.plugins.downloaded-paths }}"), every entry is a pattern; otherwise the
         * translated expression is the one pattern.
         */
        private fun resolveExpression(expression: String, contextNode: ConfigurationNode): List<String> {
            val listNode = findNamedList(expression, contextNode)
            return when {
                listNode == null -> listOf(ConfigurationUtils.translateString(expression, contextNode))
                else -> listNode.childrenList().mapNotNull { entry -> entry.raw()?.toString() }
            }
        }

        // The list that [expression] names if it is one template, or null.
        private fun findNamedList(expression: String, contextNode: ConfigurationNode): ConfigurationNode? {
            val path = ConfigurationUtils.singleTemplateExpression(expression) ?: return null
            val node = ConfigurationPaths.nodeAt(contextNode, path)
            return when {
                node.isList -> node
                else -> null
            }
        }

        private fun createGlob(pattern: String): PathMatcher? {
            val normalizedPattern = pattern.replace('\\', '/')
            return try {
                FileSystems.getDefault().getPathMatcher("glob:$normalizedPattern")
            } catch (e: IllegalArgumentException) {
                logger.warn("Skipping invalid exclude pattern '{}': {}", pattern, e.message)
                null
            }
        }

        // Relative paths are resolved against the working directory.
        private fun createExcludedPath(pattern: String): Path? {
            return try {
                Paths.get(pattern).toAbsolutePath().normalize()
            } catch (e: InvalidPathException) {
                logger.warn("Skipping invalid exclude path '{}': {}", pattern, e.message)
                null
            }
        }

        private fun containsGlobPattern(pattern: String): Boolean {
            return pattern.any { character -> character in GLOB_CHARACTERS }
        }

        private const val GLOB_CHARACTERS = "*?[{"
    }
}
