package app.simplecloud.serverhost.runtime.secrets.files

import org.spongepowered.configurate.ConfigurationNode

/** The values that placeholders resolve to: the network's secrets and environment variables. */
internal class SecretExpressionValues(
    private val secrets: Map<String, String>,
    private val environmentVariables: Map<String, String> = emptyMap(),
) {
    operator fun get(reference: SecretExpressionReference): String? = when (reference.source) {
        SecretExpressionSource.SECRETS -> secrets[reference.key]
        SecretExpressionSource.ENVIRONMENT_VARIABLES -> environmentVariables[reference.key]
    }

    companion object {
        /** The values in the `secrets` and `env` sections of a workflow [context]. */
        fun fromContext(context: ConfigurationNode): SecretExpressionValues = SecretExpressionValues(
            secrets = readStringValues(context.node(SecretExpressionSource.SECRETS.contextSection)),
            environmentVariables = readStringValues(
                context.node(SecretExpressionSource.ENVIRONMENT_VARIABLES.contextSection),
            ),
        )
    }
}

/** The string values of the children of [section], by key. Children without a string value are left out. */
private fun readStringValues(section: ConfigurationNode): Map<String, String> {
    val entries = section.childrenMap().values.mapNotNull { node -> stringEntry(node) }
    return entries.toMap()
}

private fun stringEntry(node: ConfigurationNode): Pair<String, String>? {
    val value = node.string ?: return null
    return node.key().toString() to value
}
