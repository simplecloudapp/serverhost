package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.action.buildConfiguratorPlaceholders
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.ServerGroupConfig
import build.buf.gen.simplecloud.controller.v2.ServerType
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

class StartServerInformationTest {

    @Test
    fun `dynamic ports are sorted by name`() {
        val information = information(mapOf("voicechat" to 24_454, "query" to 25_566))

        information.addDynamicPort("bedrock", 19_132)

        assertEquals(listOf("bedrock", "query", "voicechat"), information.dynamicPorts.keys.toList())
    }

    @Test
    fun `readers holding the information see ports added later`() {
        val information = information(mapOf("query" to 25_566))

        information.addDynamicPort("voicechat", 24_454)
        val placeholders = buildConfiguratorPlaceholders(information)

        assertEquals(mapOf("query" to 25_566, "voicechat" to 24_454), information.dynamicPorts)
        assertEquals(setOf(25_565, 25_566, 24_454), information.allocatedPorts)
        assertEquals("24454", placeholders["dynamic-port-voicechat"])
        assertEquals("24454", information.resolvedProperties["dynamic-port-voicechat"])
    }

    @Test
    fun `an earlier result is a snapshot`() {
        val information = information(mapOf("query" to 25_566))
        val earlier = information.dynamicPorts

        information.addDynamicPort("voicechat", 24_454)

        assertEquals(mapOf("query" to 25_566), earlier)
        assertEquals(mapOf("query" to 25_566, "voicechat" to 24_454), information.dynamicPorts)
    }

    @Test
    fun `concurrent additions are all kept`() {
        val information = information(emptyMap())
        val executor = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val additions = (0 until 200).map { index ->
                executor.submit {
                    start.await()
                    information.addDynamicPort("port-$index", 30_000 + index)
                }
            }
            start.countDown()
            additions.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        assertEquals((0 until 200).associate { "port-$it" to 30_000 + it }, information.dynamicPorts)
    }

    private fun information(dynamicPorts: Map<String, Int>): StartServerInformation {
        val baseConfig = BaseServerConfig.newBuilder()
            .setName("Lobby")
            .setType(ServerType.SERVER_TYPE_SERVER)
            .build()
        val request = StartServerRequest.newBuilder()
            .setServerId("server-1")
            .setNumericalId(7)
            .setServerGroup(ServerGroupConfig.newBuilder().setBaseConfig(baseConfig).build())
            .build()
        return StartServerInformation(request, 25_565, dynamicPorts)
    }
}
