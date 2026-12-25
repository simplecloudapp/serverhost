package app.simplecloud.serverhost.shared

import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.serialize.SerializationException
import org.spongepowered.configurate.serialize.TypeSerializer
import java.lang.reflect.Type

/**
 * Reads and writes an enum constant as its exact name, and rejects a name the enum doesn't have.
 */
object GenericEnumSerializer : TypeSerializer<Enum<*>> {
    override fun deserialize(type: Type, node: ConfigurationNode): Enum<*> {
        val value = node.string ?: throw SerializationException("No value present in node")

        if (type !is Class<*> || !type.isEnum) {
            throw SerializationException("Type is not an enum class")
        }

        @Suppress("UNCHECKED_CAST")
        return try {
            java.lang.Enum.valueOf(type as Class<out Enum<*>>, value)
        } catch (e: IllegalArgumentException) {
            throw SerializationException(type, "Invalid enum constant", e)
        }
    }

    override fun serialize(type: Type, obj: Enum<*>?, node: ConfigurationNode) {
        node.set(obj?.name)
    }
}
