package app.simplecloud.serverhost.configurator

/**
 * Resolves the templates (`{{ … }}`) in the values and paths of configurator operations. It exists so that the
 * configurator module doesn't need to know the workflow context the runtime resolves them from.
 */
interface ConfiguratorTemplates {

    /** [value], a string in an operation's data, with its templates resolved; the result is written to the file. */
    fun resolveValue(value: String): String

    /** [path], an operation's path, with its templates resolved. */
    fun resolvePath(path: String): String
}
