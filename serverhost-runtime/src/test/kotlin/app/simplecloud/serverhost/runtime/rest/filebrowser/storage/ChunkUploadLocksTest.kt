package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ChunkUploadLocksTest {

    private val locks = ChunkUploadLocks()

    @Test
    fun `try lock skips an upload whose lock is held`() {
        val held = locks.lock("upload")

        val fromOtherThread = CompletableFuture.supplyAsync { locks.tryLock("upload") }.get(5, TimeUnit.SECONDS)

        assertNull(fromOtherThread)
        held.unlock()
    }

    @Test
    fun `try lock returns the free lock of an upload`() {
        val first = locks.lock("upload")
        first.unlock()

        val tried = locks.tryLock("upload")

        assertSame(first, tried)
        assertNull(locks.tryLock("unknown"))
    }

    @Test
    fun `a thread waiting for a retired lock locks the current one`() {
        val retired = locks.lock("upload")
        val waiter = CompletableFuture.supplyAsync {
            val lock = locks.lock("upload")
            lock.unlock()
            lock
        }
        awaitQueuedThread(retired)

        locks.retire("upload", retired)
        retired.unlock()
        val current = waiter.get(5, TimeUnit.SECONDS)

        assertNotSame(retired, current)
        assertSame(current, locks.tryLock("upload"))
    }

    @Test
    fun `retiring a lock that was replaced keeps the current one`() {
        val retired = locks.lock("upload")
        locks.retire("upload", retired)
        retired.unlock()
        val current = locks.lock("upload")
        current.unlock()

        locks.retire("upload", retired)

        assertNotSame(retired, current)
        assertSame(current, locks.tryLock("upload"))
    }

    private fun awaitQueuedThread(lock: ReentrantLock) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!lock.hasQueuedThreads()) {
            assertTrue(System.nanoTime() < deadline, "no thread waited for the lock")
            Thread.onSpinWait()
        }
    }
}
