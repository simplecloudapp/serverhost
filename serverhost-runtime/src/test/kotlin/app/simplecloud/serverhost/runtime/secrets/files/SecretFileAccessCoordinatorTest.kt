package app.simplecloud.serverhost.runtime.secrets.files

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecretFileAccessCoordinatorTest {

    @TempDir
    lateinit var tempDir: Path

    private val coordinator = SecretFileAccessCoordinator()

    @Test
    fun `does not serialize access to different server directories`() {
        val firstServer = tempDir.resolve("first")
        val secondServer = tempDir.resolve("second")
        val firstLockAcquired = CountDownLatch(1)
        val releaseFirstLock = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit(
                Callable {
                    coordinator.write(firstServer) {
                        firstLockAcquired.countDown()
                        assertTrue(releaseFirstLock.await(5, TimeUnit.SECONDS))
                    }
                },
            )
            assertTrue(firstLockAcquired.await(5, TimeUnit.SECONDS))

            val second = executor.submit(
                Callable {
                    coordinator.write(secondServer) { "completed" }
                },
            )

            assertEquals("completed", second.get(5, TimeUnit.SECONDS))
            releaseFirstLock.countDown()
            first.get(5, TimeUnit.SECONDS)
        } finally {
            releaseFirstLock.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `handles overlapping multi-path scopes without deadlock`() {
        val firstServer = tempDir.resolve("first")
        val secondServer = tempDir.resolve("second")
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit(
                Callable {
                    coordinator.write(listOf(firstServer, secondServer)) { "first" }
                },
            )
            val second = executor.submit(
                Callable {
                    coordinator.write(listOf(secondServer, firstServer)) { "second" }
                },
            )

            assertEquals("first", first.get(5, TimeUnit.SECONDS))
            assertEquals("second", second.get(5, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `serializes a server directory with descendant file access`() {
        val serverDirectory = tempDir.resolve("server")
        val file = serverDirectory.resolve("plugins/example/config.yml")
        val serverLockAcquired = CountDownLatch(1)
        val releaseServerLock = CountDownLatch(1)
        val fileReadCompleted = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val serverWrite = executor.submit(
                Callable {
                    coordinator.write(serverDirectory) {
                        serverLockAcquired.countDown()
                        assertTrue(releaseServerLock.await(5, TimeUnit.SECONDS))
                    }
                },
            )
            assertTrue(serverLockAcquired.await(5, TimeUnit.SECONDS))
            val fileRead = executor.submit(
                Callable {
                    coordinator.read(file) {
                        fileReadCompleted.countDown()
                    }
                },
            )

            assertFalse(fileReadCompleted.await(200, TimeUnit.MILLISECONDS))
            releaseServerLock.countDown()
            fileRead.get(5, TimeUnit.SECONDS)
            serverWrite.get(5, TimeUnit.SECONDS)
            assertTrue(fileReadCompleted.await(5, TimeUnit.SECONDS))
        } finally {
            releaseServerLock.countDown()
            executor.shutdownNow()
        }
    }
}
