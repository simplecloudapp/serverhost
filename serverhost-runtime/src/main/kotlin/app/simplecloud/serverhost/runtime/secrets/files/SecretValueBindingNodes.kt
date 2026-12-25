package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType
import org.spongepowered.configurate.ConfigurationNode

/** Writes and reads a [SecretValueBinding] as YAML, both in the manifest and among the pending bindings. */
internal object SecretValueBindingNodes {

    fun write(node: ConfigurationNode, binding: SecretValueBinding) {
        node.node("type").set(binding.type.name)
        node.node("configuration-path").setList(String::class.java, binding.configurationPath)
        node.node("template-value").set(binding.templateValue)
        node.node("materialized-value-sha256").set(binding.materializedValueSha256)
        node.node("secrets").setList(String::class.java, binding.secretKeys)
    }

    fun read(node: ConfigurationNode): SecretValueBinding {
        val typeName = requireNotNull(node.node("type").string) { "Secret value binding is missing its type" }
        val templateValue = requireNotNull(node.node("template-value").string) {
            "Secret value binding is missing its template value"
        }
        val materializedValueSha256 = requireNotNull(node.node("materialized-value-sha256").string) {
            "Secret value binding is missing its materialized fingerprint"
        }
        return SecretValueBinding(
            type = ConfiguratorType.valueOf(typeName),
            configurationPath = node.node("configuration-path").getList(String::class.java).orEmpty(),
            templateValue = templateValue,
            materializedValueSha256 = materializedValueSha256,
            secretKeys = node.node("secrets").getList(String::class.java).orEmpty(),
        )
    }
}
