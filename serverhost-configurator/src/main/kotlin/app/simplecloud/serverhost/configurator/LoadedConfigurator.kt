package app.simplecloud.serverhost.configurator

/**
 * A configurator's YAML [content], with the name messages show for it: a local configurator's name, or a remote one's
 * URL without the user info, query and fragment, which may hold a secret such as a token.
 */
data class LoadedConfigurator(val nameInMessages: String, val content: String)
