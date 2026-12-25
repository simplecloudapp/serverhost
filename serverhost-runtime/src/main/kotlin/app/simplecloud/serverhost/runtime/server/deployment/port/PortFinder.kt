package app.simplecloud.serverhost.runtime.server.deployment.port

import java.io.IOException
import java.net.DatagramSocket
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The ports this serverhost has handed out, and the server that owns each of them. Create one per runtime and share
 * it, so no port is handed out twice. Only the owner of a port can release it, so a server that shares a port with
 * another one (after a restart) can't free it while the other one still uses it.
 */
class PortFinder {
    private val lock = ReentrantLock()
    private val portOwners = ConcurrentHashMap<Int, String>()

    /**
     * Hands out the first port in [intRange] that no server owns and nothing on this machine binds (TCP and UDP), to
     * [owner].
     */
    fun findAvailablePort(intRange: IntRange, owner: String): Int {
        lock.withLock {
            for (port in intRange) {
                if (portOwners.containsKey(port)) continue

                if (isPortAvailable(port)) {
                    portOwners[port] = owner
                    return port
                }
            }
            throw RuntimeException("No available port found in range ${intRange.first}-${intRange.last}")
        }
    }

    /**
     * Reserves every port that no other server owns for [owner], and returns the ports another server owns.
     */
    fun reservePorts(ports: Collection<Int>, owner: String): Set<Int> {
        lock.withLock {
            val distinctPorts = ports.toSet()
            require(distinctPorts.all { it in VALID_PORTS }) {
                "Ports must be between ${VALID_PORTS.first} and ${VALID_PORTS.last}"
            }
            val (ownedByOthers, reservable) = distinctPorts.partition { port ->
                portOwners.getOrDefault(port, owner) != owner
            }
            reservable.forEach { port -> portOwners[port] = owner }
            return ownedByOthers.toSet()
        }
    }

    /**
     * Releases [port] if [owner] owns it.
     */
    fun releasePort(port: Int, owner: String) {
        lock.withLock {
            portOwners.remove(port, owner)
        }
    }

    /**
     * Releases those of [ports] that [owner] owns.
     */
    fun releasePorts(ports: Collection<Int>, owner: String) {
        lock.withLock {
            ports.forEach { port -> portOwners.remove(port, owner) }
        }
    }

    private fun isPortAvailable(port: Int): Boolean {
        return try {
            ServerSocket(port).use {
                DatagramSocket(port).use { true }
            }
        } catch (e: IOException) {
            false
        }
    }
}
