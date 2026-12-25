package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue
import org.spongepowered.configurate.ConfigurationNode
import java.io.File

/**
 * The format of a config file, such as YAML or TOML. It exists so that each `ConfiguratorType` entry decides its
 * format in one place: configurators write files through [write] and [keyPath], and the apply-secrets step and the
 * file browser's view of a secret-managed file read and render their values through the other members.
 *
 * A value's path lists the keys from the root down to the value; in lists, the index is the key.
 */
interface ConfigFileFormat {

    /** The file name extensions of this format, in lower case. */
    val fileExtensions: Set<String>

    /** Whether a path can hold a list index, which points to another value once the list changes. */
    val pathsIndexLists: Boolean

    /** Whether readers tell a number or a boolean from a string with the same text. */
    val typedScalars: Boolean

    /**
     * Merges [data], the data of a configurator operation, into [file] and saves it; the values of [data] win. The
     * parent directory must exist. Throws [IllegalArgumentException] naming the value if [data] can't be written in
     * this format.
     */
    fun write(data: ConfigurationNode, file: File)

    /**
     * The path a key of a configurator operation's data is written to; a dotted key is one key unless the format
     * splits it.
     */
    fun keyPath(key: String): List<String> = listOf(key)

    /** The scalar values of [content] at unambiguous paths, or null if parsing fails. */
    fun readValues(content: String): Map<List<String>, String>?

    /**
     * [content] with the values at the paths of [values] replaced in its text, keeping its layout and comments, or null
     * if this format can't do that for [content].
     */
    fun renderPreservingSource(content: String, values: Map<List<String>, ScalarValue>): String?

    /** [content] parsed, with [values] set at their paths and serialized again, or null if this format can't. */
    fun reserialize(content: String, values: Map<List<String>, ScalarValue>): String?
}
