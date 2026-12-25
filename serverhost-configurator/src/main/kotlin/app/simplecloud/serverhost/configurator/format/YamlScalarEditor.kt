package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue
import org.spongepowered.configurate.yaml.internal.snakeyaml.DumperOptions.ScalarStyle
import org.spongepowered.configurate.yaml.internal.snakeyaml.LoaderOptions
import org.spongepowered.configurate.yaml.internal.snakeyaml.Yaml
import org.spongepowered.configurate.yaml.internal.snakeyaml.constructor.SafeConstructor
import org.spongepowered.configurate.yaml.internal.snakeyaml.error.YAMLException
import org.spongepowered.configurate.yaml.internal.snakeyaml.nodes.MappingNode
import org.spongepowered.configurate.yaml.internal.snakeyaml.nodes.Node
import org.spongepowered.configurate.yaml.internal.snakeyaml.nodes.ScalarNode
import org.spongepowered.configurate.yaml.internal.snakeyaml.nodes.SequenceNode
import org.spongepowered.configurate.yaml.internal.snakeyaml.nodes.Tag
import java.io.StringReader

/** Edit just the scalar spans. Reserializing a collection through Configurate can drop unrelated null entries. */
internal object YamlScalarEditor {

    fun render(content: String, values: Map<List<String>, ScalarValue>): String? {
        val root = parse(content) ?: return null
        val replacements = buildList {
            for ((path, value) in values) {
                val scalar = scalarAt(root, path) ?: return null
                add(replacement(content, scalar, value.literal))
            }
        }
        // An alias can send two different paths to the same scalar.
        val starts = replacements.map(ScalarReplacement::start)
        if (starts.distinct().size != starts.size) return null
        return ScalarText.applyReplacements(content, replacements)
    }

    private fun parse(content: String): Node? = try {
        // Configurate accepts tabs and expands merge keys on load. We need the merged paths during composition.
        val options = LoaderOptions().setAcceptTabs(true)
        options.isMergeOnCompose = true
        options.codePointLimit = Int.MAX_VALUE
        Yaml(options).compose(StringReader(content))
    } catch (_: YAMLException) {
        null
    }

    private fun scalarAt(node: Node?, path: List<String>, depth: Int = 0): ScalarNode? = when {
        depth == path.size && node is ScalarNode && node.tag != Tag.NULL -> node

        depth == path.size -> null

        node is MappingNode -> {
            // Numeric and quoted keys can share a spelling. Only the full path identifies the value.
            val matches = node.value.filter { entry -> keyName(entry.keyNode) == path[depth] }
            matches.firstNotNullOfOrNull { entry -> scalarAt(entry.valueNode, path, depth + 1) }
        }

        node is SequenceNode -> scalarAt(sequenceItem(node, path[depth]), path, depth + 1)

        else -> null
    }

    // Manifest paths use the parsed key's spelling. For example, an unquoted 01 becomes the number 1.
    private fun keyName(node: Node): String? = when {
        node !is ScalarNode -> null
        node.tag == Tag.STR -> node.value
        else -> ScalarKeyConstructor().name(node)
    }

    private class ScalarKeyConstructor : SafeConstructor(LoaderOptions()) {
        fun name(node: ScalarNode): String = constructObject(node).toString()
    }

    // Configurate omits nulls from its array indices, which are also the paths stored in existing manifests.
    private fun sequenceItem(parent: SequenceNode, key: String): Node? {
        val index = key.toIntOrNull() ?: return null
        val items = parent.value.filterNot { item -> item.tag == Tag.NULL }
        return items.getOrNull(index)
    }

    private fun replacement(content: String, node: ScalarNode, value: String): ScalarReplacement {
        // SnakeYAML measures positions in Unicode code points. Kotlin strings use UTF-16 offsets.
        val start = content.offsetByCodePoints(0, node.startMark.index)
        // A block scalar includes the line break before the next key.
        val end = content.offsetByCodePoints(0, node.endMark.index)
        val scalar = content.substring(start, end)
        val length = scalar.trimEnd('\r', '\n').length
        val anchored = when (val anchor = node.anchor) {
            null -> value
            else -> "&$anchor $value"
        }
        val comment = blockHeaderComment(node, scalar)
        return ScalarReplacement(start, start + length, anchored + comment)
    }

    private fun blockHeaderComment(node: ScalarNode, scalar: String): String {
        if (node.scalarStyle != ScalarStyle.LITERAL && node.scalarStyle != ScalarStyle.FOLDED) return ""
        val header = scalar.takeWhile { character -> character !in "\r\n\u0085\u2028\u2029" }
        val start = header.indexOf('#')
        return when {
            start < 0 -> ""
            else -> " " + header.substring(start)
        }
    }
}
