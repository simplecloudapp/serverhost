package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue
import org.spongepowered.configurate.ConfigurationNode
import java.io.File

/** Text files. The whole file is one value, at the empty path, and a configurator replaces it. */
object TextFormat : ConfigFileFormat {

    private val wholeFile = emptyList<String>()

    override val fileExtensions: Set<String> = setOf("txt")

    override val pathsIndexLists: Boolean = false

    override val typedScalars: Boolean = false

    override fun write(data: ConfigurationNode, file: File) {
        val text = requireNotNull(data.string) { "The data of a TXT file must be text" }
        file.writeText(text)
    }

    override fun readValues(content: String): Map<List<String>, String> = mapOf(wholeFile to content)

    override fun renderPreservingSource(content: String, values: Map<List<String>, ScalarValue>): String? {
        return when (values.keys) {
            setOf(wholeFile) -> values.getValue(wholeFile).text
            else -> null
        }
    }

    override fun reserialize(content: String, values: Map<List<String>, ScalarValue>): String? = null
}
