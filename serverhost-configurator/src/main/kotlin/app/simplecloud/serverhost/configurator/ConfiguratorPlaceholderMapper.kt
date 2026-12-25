package app.simplecloud.serverhost.configurator

/**
 * Replaces the `%name%` placeholders of a configurator: in its YAML text before it is parsed, so that users can write
 * unquoted values such as `port: %port%`, and in each string of an inline configurator.
 *
 * Values are inserted verbatim, without YAML quoting: a value with YAML syntax, such as `: ` or a leading `{`, changes
 * the YAML around it. The placeholders are replaced one name after another, in the order of the map and then
 * `forwarding-secret`; a value that holds a placeholder whose turn comes later is expanded too.
 */
object ConfiguratorPlaceholderMapper {

    /** [templatedString] with each `%name%` replaced by the value of name in [placeholders] or [forwardingSecret]. */
    fun map(templatedString: String, placeholders: Map<String, String>, forwardingSecret: String): String {
        val allPlaceholders = placeholders + ("forwarding-secret" to forwardingSecret)
        return allPlaceholders.entries.fold(templatedString) { text, (name, value) -> text.replace("%$name%", value) }
    }
}
