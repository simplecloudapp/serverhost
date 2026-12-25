package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Coordinates overlapping server and file paths while allowing unrelated servers to proceed independently. */
class SecretFileAccessCoordinator {

    private val stateLock = ReentrantLock()
    private val lockReleased = stateLock.newCondition()

    // Read and written only while holding stateLock, whose condition the waiting threads need; an atomic because the
    // style guide allows no var.
    private val activeLocks = AtomicReference(emptyList<SecretFileAccessLock>())

    internal fun <T> read(path: Path, action: () -> T): T = withLock(listOf(path), write = false, action)

    internal fun <T> write(path: Path, action: () -> T): T = write(listOf(path), action)

    internal fun <T> write(paths: Collection<Path>, action: () -> T): T = withLock(paths, write = true, action)

    private fun <T> withLock(
        paths: Collection<Path>,
        write: Boolean,
        action: () -> T,
    ): T {
        val normalizedPaths = normalize(paths)
        if (normalizedPaths.isEmpty()) return action()
        val lock = SecretFileAccessLock(Thread.currentThread(), normalizedPaths, write)
        stateLock.withLock {
            while (activeLocks.get().any { active -> active.conflictsWith(lock) }) {
                lockReleased.await()
            }
            activeLocks.set(activeLocks.get() + lock)
        }
        return try {
            action()
        } finally {
            stateLock.withLock {
                val locks = activeLocks.get()
                check(lock in locks) { "Secret file access lock was not active" }
                activeLocks.set(locks - lock)
                lockReleased.signalAll()
            }
        }
    }

    private fun normalize(paths: Collection<Path>): List<Path> {
        val normalizedPaths = paths
            .map { path -> path.toAbsolutePath().normalize() }
            .distinct()
            .sortedWith(compareBy<Path>(Path::getNameCount).thenBy(Path::toString))
        return normalizedPaths.filterIndexed { index, path ->
            normalizedPaths.take(index).none { parent -> path.startsWith(parent) }
        }
    }
}
