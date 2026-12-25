package app.simplecloud.serverhost.runtime.server.deployment.port

import java.net.DatagramSocket
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PortFinderTest {

    private val portFinder = PortFinder()

    @Test
    fun `does not allocate a port already bound for udp`() {
        DatagramSocket(0).use { socket ->
            assertFailsWith<RuntimeException> {
                portFinder.findAvailablePort(socket.localPort..socket.localPort, OWNER)
            }
        }
    }

    @Test
    fun `does not allocate a recovered reservation before the port is bound`() {
        val port = ServerSocket(0).use { it.localPort }

        try {
            assertTrue(portFinder.reservePorts(listOf(port), OWNER).isEmpty())
            assertFailsWith<RuntimeException> {
                portFinder.findAvailablePort(port..port, OWNER)
            }

            portFinder.releasePort(port, OWNER)
            assertEquals(port, portFinder.findAvailablePort(port..port, OWNER))
        } finally {
            portFinder.releasePort(port, OWNER)
        }
    }

    @Test
    fun `hands out each port once across threads`() {
        val first = ServerSocket(0).use { it.localPort }
        val range = first..minOf(first + 200, 65_535)
        val executor = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val allocated = try {
            val allocations = (1..20).map {
                executor.submit<Int> {
                    start.await()
                    portFinder.findAvailablePort(range, OWNER)
                }
            }
            start.countDown()
            allocations.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        try {
            assertEquals(allocated.size, allocated.toSet().size)
        } finally {
            portFinder.releasePorts(allocated, OWNER)
        }
    }

    @Test
    fun `instances do not share reservations`() {
        val port = ServerSocket(0).use { it.localPort }
        val other = PortFinder()

        try {
            assertTrue(portFinder.reservePorts(listOf(port), OWNER).isEmpty())
            assertEquals(port, other.findAvailablePort(port..port, OWNER))
        } finally {
            portFinder.releasePort(port, OWNER)
            other.releasePort(port, OWNER)
        }
    }

    @Test
    fun `reserves the ports no other server owns and returns the ones it does`() {
        val (shared, free) = List(2) { ServerSocket(0).use { it.localPort } }

        try {
            assertTrue(portFinder.reservePorts(listOf(shared), OTHER_OWNER).isEmpty())

            assertEquals(setOf(shared), portFinder.reservePorts(listOf(shared, free), OWNER))
            assertEquals(setOf(free), portFinder.reservePorts(listOf(free), OTHER_OWNER))
        } finally {
            portFinder.releasePorts(listOf(shared), OTHER_OWNER)
            portFinder.releasePorts(listOf(free), OWNER)
        }
    }

    @Test
    fun `a server can't release a port another server owns`() {
        val port = ServerSocket(0).use { it.localPort }

        try {
            assertTrue(portFinder.reservePorts(listOf(port), OTHER_OWNER).isEmpty())

            portFinder.releasePort(port, OWNER)
            portFinder.releasePorts(listOf(port), OWNER)

            assertEquals(setOf(port), portFinder.reservePorts(listOf(port), OWNER))
        } finally {
            portFinder.releasePort(port, OTHER_OWNER)
        }
    }

    private companion object {
        private const val OWNER = "server-1"
        private const val OTHER_OWNER = "server-2"
    }
}
