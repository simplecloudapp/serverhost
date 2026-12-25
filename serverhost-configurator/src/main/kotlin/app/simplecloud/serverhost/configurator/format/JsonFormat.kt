package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.spongepowered.configurate.ConfigurateException
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.gson.GsonConfigurationLoader
import java.io.File

/** JSON files. Values can only be put back by serializing the file again, indented with two spaces. */
object JsonFormat : ConfigFileFormat {

    // Indented like Configurate writes JSON, so that a replaced value doesn't put the whole file on one line.
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

    override val fileExtensions: Set<String> = setOf("json")

    override val pathsIndexLists: Boolean = true

    override val typedScalars: Boolean = true

    override fun write(data: ConfigurationNode, file: File) {
        val loader = GsonConfigurationLoader.builder().file(file).build()
        if (file.exists()) {
            ConfigurationNodeMerge.mergeExisting(data, loader.load())
        }
        loader.save(data)
    }

    override fun readValues(content: String): Map<List<String>, String>? {
        return try {
            val root = GsonConfigurationLoader.builder().buildAndLoadString(content)
            ConfigurationNodeValues.valuesOf(root)
        } catch (_: ConfigurateException) {
            null
        }
    }

    override fun renderPreservingSource(content: String, values: Map<List<String>, ScalarValue>): String? = null

    // Configurate omits null fields on save. Keep them when changing a sibling such as a port.
    override fun reserialize(content: String, values: Map<List<String>, ScalarValue>): String? {
        return try {
            val root = JsonParser.parseString(content)
            gson.toJson(replace(root, emptyList(), values)) + "\n"
        } catch (_: JsonParseException) {
            null
        }
    }

    private fun replace(
        node: JsonElement,
        path: List<String>,
        values: Map<List<String>, ScalarValue>,
    ): JsonElement = when {
        node.isJsonObject -> {
            for (entry in node.asJsonObject.entrySet()) {
                entry.setValue(replace(entry.value, path + entry.key, values))
            }
            node
        }

        node.isJsonArray -> {
            val array = node.asJsonArray
            // Configurate and existing manifests count only non-null elements in a list path.
            val entries = array.withIndex().filterNot { entry -> entry.value.isJsonNull }
            for ((index, entry) in entries.withIndex()) {
                array.set(entry.index, replace(entry.value, path + index.toString(), values))
            }
            node
        }

        node.isJsonPrimitive && path in values -> jsonValue(values.getValue(path))

        else -> node
    }

    private fun jsonValue(value: ScalarValue): JsonPrimitive = when (value) {
        is ScalarValue.Text -> JsonPrimitive(value.text)
        is ScalarValue.Integer -> JsonPrimitive(value.value)
        is ScalarValue.Bool -> JsonPrimitive(value.value)
        is ScalarValue.Decimal -> JsonPrimitive(value.value)
    }
}
