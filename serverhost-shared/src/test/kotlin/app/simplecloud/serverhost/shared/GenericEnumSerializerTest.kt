package app.simplecloud.serverhost.shared

import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.serialize.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GenericEnumSerializerTest {

    @Test
    fun `reads and writes constants by name and rejects unknown ones`() {
        val node = BasicConfigurationNode.root()
        GenericEnumSerializer.serialize(TestKind::class.java, TestKind.SPECIAL, node)

        assertEquals("SPECIAL", node.string)
        assertEquals(TestKind.SPECIAL, GenericEnumSerializer.deserialize(TestKind::class.java, node))
        assertFailsWith<SerializationException> {
            GenericEnumSerializer.deserialize(TestKind::class.java, node.set("UNKNOWN"))
        }
        assertFailsWith<SerializationException> {
            GenericEnumSerializer.deserialize(String::class.java, node.set("SPECIAL"))
        }
    }
}
