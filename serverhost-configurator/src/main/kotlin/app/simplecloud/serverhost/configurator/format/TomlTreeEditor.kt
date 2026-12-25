package app.simplecloud.serverhost.configurator.format

import com.electronwill.nightconfig.core.Config
import com.electronwill.nightconfig.core.UnmodifiableConfig

/** Sets existing values in a parsed TOML tree of configs (tables) and lists (arrays). */
internal object TomlTreeEditor {

    fun <T : Any> setValue(
        root: Config,
        path: List<String>,
        value: T,
    ) {
        require(path.isNotEmpty()) { "TOML bindings must identify a scalar value" }
        setInConfig(root, path, path, value)
    }

    /** Sets [segments], the rest of [path], below [config]. */
    private fun <T : Any> setInConfig(
        config: UnmodifiableConfig,
        segments: List<String>,
        path: List<String>,
        value: T,
    ) {
        val key = segments.first()
        when {
            segments.size == 1 -> setConfigValue(config, key, path, value)
            else -> setInChild(containerOf(config.valueMap()[key]), segments.drop(1), path, value)
        }
    }

    /** Sets [segments], the rest of [path], below [list]. */
    private fun <T : Any> setInList(
        list: List<*>,
        segments: List<String>,
        path: List<String>,
        value: T,
    ) {
        val index = segments.first().toInt()
        when {
            segments.size == 1 -> setListValue(list, index, path, value)
            else -> setInChild(containerOf(list[index]), segments.drop(1), path, value)
        }
    }

    /** Sets [segments], the rest of [path], below [child], which is `null` if the path does not exist. */
    private fun <T : Any> setInChild(
        child: Container?,
        segments: List<String>,
        path: List<String>,
        value: T,
    ) {
        when (child) {
            is Container.Table -> setInConfig(child.config, segments, path, value)
            is Container.Array -> setInList(child.list, segments, path, value)
            null -> throw IllegalArgumentException("TOML binding path does not exist: ${path.joinToString(".")}")
        }
    }

    /** [value] as a container if it is a table or an array, otherwise `null`. */
    private fun <T : Any> containerOf(value: T?): Container? = when (value) {
        is UnmodifiableConfig -> Container.Table(value)
        is List<*> -> Container.Array(value)
        else -> null
    }

    private fun <T : Any> setConfigValue(
        config: UnmodifiableConfig,
        key: String,
        path: List<String>,
        value: T,
    ) {
        when (config) {
            is Config -> {
                require(config.contains(listOf(key))) { "TOML binding path does not exist: ${path.joinToString(".")}" }
                config.update(listOf(key), value)
            }

            else -> throw immutablePath(path)
        }
    }

    private fun <T : Any> setListValue(
        list: List<*>,
        index: Int,
        path: List<String>,
        value: T,
    ) {
        when (list) {
            is MutableList<*> -> {
                @Suppress("UNCHECKED_CAST")
                (list as MutableList<in T>)[index] = value
            }

            else -> throw immutablePath(path)
        }
    }

    private fun immutablePath(path: List<String>): IllegalArgumentException =
        IllegalArgumentException("TOML binding path does not identify a mutable value: ${path.joinToString(".")}")

    /** A value of the tree that a path can go on into: a table or an array. */
    private sealed interface Container {
        data class Table(val config: UnmodifiableConfig) : Container

        data class Array(val list: List<*>) : Container
    }
}
