package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType

/** Whether text replacement fits the bindings, the file needs structured rendering or neither is safe. */
internal sealed interface CheckedSubstitution {
    data object Text : CheckedSubstitution
    data object Unresolved : CheckedSubstitution

    data class Rendered(
        val content: String,
        val substitutions: Int,
        val materializedLocations: Set<Pair<ConfiguratorType, List<String>>>,
    ) : CheckedSubstitution
}
