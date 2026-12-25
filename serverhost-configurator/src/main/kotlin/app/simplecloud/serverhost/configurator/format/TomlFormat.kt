package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue
import com.electronwill.nightconfig.core.Config
import com.electronwill.nightconfig.core.file.CommentedFileConfig
import com.electronwill.nightconfig.core.io.ParsingException
import com.electronwill.nightconfig.toml.TomlParser
import com.electronwill.nightconfig.toml.TomlWriter
import org.spongepowered.configurate.ConfigurationNode
import java.io.File

/** TOML files. Configurators write a dotted key into nested tables; arrays are walked like tables keyed by index. */
object TomlFormat : ConfigFileFormat {

    override val fileExtensions: Set<String> = setOf("toml")

    override val pathsIndexLists: Boolean = true

    override val typedScalars: Boolean = true

    override fun write(data: ConfigurationNode, file: File) {
        val values = writableValues(data)
        val config = CommentedFileConfig.builder(file).sync().build()
        try {
            if (file.exists()) {
                config.load()
            }
            config.bulkUpdate { root -> merge(root, values) }
            config.save()
        } finally {
            config.close()
        }
    }

    /** night-config splits a key at its dots: `networking.proxy.enabled` is written to `[networking.proxy]`. */
    override fun keyPath(key: String): List<String> = key.split('.')

    override fun readValues(content: String): Map<List<String>, String>? {
        return try {
            val config = TomlParser().parse(content)
            TomlTreeValues.valuesOf(config)
        } catch (_: ParsingException) {
            null
        }
    }

    override fun renderPreservingSource(content: String, values: Map<List<String>, ScalarValue>): String? =
        TomlScalarEditor.render(content, values)

    override fun reserialize(content: String, values: Map<List<String>, ScalarValue>): String? {
        return try {
            val config = TomlParser().parse(content)
            for ((path, value) in values) {
                setValue(config, path, value)
            }
            TomlWriter().writeToString(config)
        } catch (_: ParsingException) {
            null
        } catch (_: IllegalArgumentException) {
            // TomlTreeEditor rejects a path that holds no value it can set.
            null
        }
    }

    private fun setValue(config: Config, path: List<String>, value: ScalarValue) {
        when (value) {
            is ScalarValue.Text -> TomlTreeEditor.setValue(config, path, value.text)
            is ScalarValue.Integer -> TomlTreeEditor.setValue(config, path, value.value)
            is ScalarValue.Bool -> TomlTreeEditor.setValue(config, path, value.value)
            is ScalarValue.Decimal -> TomlTreeEditor.setValue(config, path, value.value)
        }
    }

    // A key without a value never gets here: configurate leaves it out of its parent.
    private fun writableValues(data: ConfigurationNode): Map<String, *> {
        val children = data.childrenMap().mapKeys { (key, _) -> key.toString() }
        return children.mapValues { (_, node) -> node.raw() }
    }

    private fun merge(config: Config, values: Map<*, *>) {
        for ((key, value) in values) {
            val path = key.toString()
            when (value) {
                is Map<*, *> -> mergeTable(config, path, value)
                else -> config.update(path, value)
            }
        }
    }

    /** Merges [values] into the table at [path], which is created if [config] has none there. */
    private fun mergeTable(config: Config, path: String, values: Map<*, *>) {
        val table = when {
            Config::class.java.isInstance(config.get(path)) -> config.get<Config>(path)
            else -> config.createSubConfig()
        }
        merge(table, values)
        config.update(path, table)
    }
}
