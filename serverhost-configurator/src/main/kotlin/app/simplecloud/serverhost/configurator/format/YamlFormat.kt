package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue
import org.spongepowered.configurate.ConfigurateException
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.io.File

/** YAML files; configurators write them in block style. */
object YamlFormat : ConfigFileFormat {

    override val fileExtensions: Set<String> = setOf("yml", "yaml")

    override val pathsIndexLists: Boolean = true

    override val typedScalars: Boolean = true

    override fun write(data: ConfigurationNode, file: File) {
        val loader = YamlConfigurationLoader.builder().nodeStyle(NodeStyle.BLOCK).file(file).build()
        if (file.exists()) {
            ConfigurationNodeMerge.mergeExisting(data, loader.load())
        }
        loader.save(data)
    }

    override fun readValues(content: String): Map<List<String>, String>? {
        return try {
            val root = YamlConfigurationLoader.builder().buildAndLoadString(content)
            ConfigurationNodeValues.valuesOf(root)
        } catch (_: ConfigurateException) {
            null
        }
    }

    override fun renderPreservingSource(content: String, values: Map<List<String>, ScalarValue>): String? =
        YamlScalarEditor.render(content, values)

    override fun reserialize(content: String, values: Map<List<String>, ScalarValue>): String? {
        return try {
            val root = YamlConfigurationLoader.builder().buildAndLoadString(content)
            ConfigurationNodeValues.setValues(root, values)
            YamlConfigurationLoader.builder().buildAndSaveString(root)
        } catch (_: ConfigurateException) {
            null
        }
    }
}
