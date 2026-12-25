package app.simplecloud.serverhost.workflows.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.Watchable
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DirectoryTreeWatcherTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `lost events pass the whole directory on`() {
        val changes = CopyOnWriteArrayList<Path>()
        val scope = CoroutineScope(Dispatchers.IO)
        val watcher = DirectoryTreeWatcher(directory, scope, Dispatchers.IO) { path -> changes.add(path) }
        val overflow = event(StandardWatchEventKinds.OVERFLOW, context = null)

        watcher.watch()
        watcher.handleEvent(key(directory), overflow)
        watcher.close()
        scope.cancel()

        assertEquals(listOf(directory), changes)
    }

    // The JDK's polling watch service (macOS) checks each directory 2 seconds after its registration and cancels the
    // key of one that disappeared. Closing the service while it does deadlocked. Each round closes at another point of
    // those checks, which take about as long as the registration did.
    @Test
    fun `close returns while the watch service cancels the keys of removed directories`() {
        assumeTrue(usesPollingWatchService(), "only the polling watch service cancels keys this way")
        val scope = CoroutineScope(Dispatchers.IO)

        for (round in 0 until CLOSE_ROUNDS) {
            val closed = closeWhileKeysOfRemovedDirectoriesAreCancelled(scope, directory.resolve("round-$round"), round)

            assertTrue(closed, "close() still blocked after ${CLOSE_TIMEOUT_MS}ms in round $round")
        }
        scope.cancel()
    }

    // A renamed directory keeps its file key (on Unix its inode), so registering its new name would give the key of its
    // old name, which the JDK's polling watch service (macOS) cancels once it finds the old name gone. That service checks
    // a key 2 seconds after its registration. The test registers the new name itself halfway to the first check, so that
    // the old name's key is checked only after the service has reported and registered the new name too.
    @Test
    fun `a renamed directory is watched under its new name`() {
        val changes = CopyOnWriteArrayList<Path>()
        val scope = CoroutineScope(Dispatchers.IO)
        val watcher = DirectoryTreeWatcher(directory, scope, Dispatchers.IO) { path -> changes.add(path) }
        val before = directory.resolve("before").createDirectories()
        val after = directory.resolve("after")
        val createdAfter = event(StandardWatchEventKinds.ENTRY_CREATE, context = after.fileName)

        watcher.watch()
        Thread.sleep(FIRST_POLL_MS / 2)
        Files.move(before, after)
        watcher.handleEvent(key(directory), createdAfter)
        // The service reports the new name too and registers it again; a file created before that would be in the new
        // key's first listing and not be reported.
        val reportedByTheService = awaitChange(changes, after, count = 2)
        val added = after.resolve("added.yml")
        added.writeText("steps: []")
        val addedReported = awaitChange(changes, added, count = 1)
        watcher.close()
        scope.cancel()

        assertTrue(reportedByTheService, "the watch service didn't report the renamed directory")
        assertTrue(addedReported, "a file created in the renamed directory wasn't reported")
    }

    // Registering a directory again after lost events, while the polling watch service cancels the key of its old name,
    // deadlocked. The rounds run at the same time, each with its own watch service, and each registers again at another
    // point of its service's first checks, which take about as long as the registration did.
    @Test
    fun `registering renamed directories again returns while the watch service cancels their old keys`() {
        assumeTrue(usesPollingWatchService(), "only the polling watch service cancels keys this way")
        val scope = CoroutineScope(Dispatchers.IO)
        val trees = (0 until REGISTER_ROUNDS).map { round -> watchAndRename(scope, directory.resolve("round-$round")) }

        val registering = trees.mapIndexed { round, tree ->
            thread(isDaemon = true) { registerAgainDuringFirstChecks(tree, round) }
        }
        val deadline = System.nanoTime() + (FIRST_POLL_MS + CLOSE_TIMEOUT_MS) * NANOS_PER_MILLI
        for (thread in registering) {
            thread.join(maxOf(1, (deadline - System.nanoTime()) / NANOS_PER_MILLI))
        }
        val blockedRounds = registering.indices.filter { round -> registering[round].isAlive }
        val finishedTrees = trees.filterIndexed { round, _ -> round !in blockedRounds }
        for (tree in finishedTrees) {
            tree.watcher.close()
        }
        scope.cancel()

        assertEquals(emptyList(), blockedRounds, "registering again still blocked in these rounds")
    }

    // Watches [root] with directories below it, then renames those directories.
    private fun watchAndRename(scope: CoroutineScope, root: Path): RenamedTree {
        val subdirectories = (0 until REMOVED_DIRECTORIES).map { index -> root.resolve("directory-$index") }
        for (subdirectory in subdirectories) {
            subdirectory.createDirectories()
        }
        val watcher = DirectoryTreeWatcher(root, scope, Dispatchers.IO) { }
        val registrationStart = System.nanoTime()
        watcher.watch()
        val registrationMs = (System.nanoTime() - registrationStart) / NANOS_PER_MILLI
        for (subdirectory in subdirectories) {
            Files.move(subdirectory, subdirectory.resolveSibling("renamed-${subdirectory.fileName}"))
        }
        return RenamedTree(root, watcher, registrationStart, registrationMs)
    }

    private fun registerAgainDuringFirstChecks(tree: RenamedTree, round: Int) {
        val overflow = event(StandardWatchEventKinds.OVERFLOW, context = null)
        val registerAtMs = FIRST_POLL_MS + tree.registrationMs * round / REGISTER_ROUNDS
        val elapsedMs = (System.nanoTime() - tree.registrationStart) / NANOS_PER_MILLI
        Thread.sleep(maxOf(0, registerAtMs - elapsedMs))
        tree.watcher.handleEvent(key(tree.root), overflow)
    }

    private class RenamedTree(
        val root: Path,
        val watcher: DirectoryTreeWatcher,
        val registrationStart: Long,
        val registrationMs: Long,
    )

    // Waits until [changes] holds [path] [count] times; returns whether it did in time.
    private fun awaitChange(changes: List<Path>, path: Path, count: Int): Boolean {
        val deadline = System.nanoTime() + CHANGE_TIMEOUT_MS * NANOS_PER_MILLI
        while (changes.count { change -> change == path } < count && System.nanoTime() < deadline) {
            Thread.sleep(CHANGE_POLL_MS)
        }
        return changes.count { change -> change == path } >= count
    }

    // Returns whether close() returned in time.
    private fun closeWhileKeysOfRemovedDirectoriesAreCancelled(scope: CoroutineScope, root: Path, round: Int): Boolean {
        val subdirectories = (0 until REMOVED_DIRECTORIES).map { index -> root.resolve("directory-$index") }
        for (subdirectory in subdirectories) {
            subdirectory.createDirectories()
        }
        val watcher = DirectoryTreeWatcher(root, scope, Dispatchers.IO) { }
        val registrationStart = System.nanoTime()
        watcher.watch()
        val registrationMs = (System.nanoTime() - registrationStart) / NANOS_PER_MILLI
        for (subdirectory in subdirectories) {
            subdirectory.deleteExisting()
        }
        val closeAtMs = FIRST_POLL_MS + registrationMs * (round + 1) / (CLOSE_ROUNDS + 1)
        val elapsedMs = (System.nanoTime() - registrationStart) / NANOS_PER_MILLI
        Thread.sleep(maxOf(0, closeAtMs - elapsedMs))

        val closing = thread(isDaemon = true) { watcher.close() }
        closing.join(CLOSE_TIMEOUT_MS)
        return !closing.isAlive
    }

    private fun usesPollingWatchService(): Boolean = FileSystems.getDefault().newWatchService().use { service ->
        service.javaClass.simpleName == "PollingWatchService"
    }

    private fun <T> event(kind: WatchEvent.Kind<T>, context: T?): WatchEvent<T> = object : WatchEvent<T> {
        override fun kind(): WatchEvent.Kind<T> = kind

        override fun count(): Int = 1

        override fun context(): T? = context
    }

    private fun key(watched: Path): WatchKey = object : WatchKey {
        override fun isValid(): Boolean = true

        override fun pollEvents(): List<WatchEvent<*>> = emptyList()

        override fun reset(): Boolean = true

        override fun cancel() = Unit

        override fun watchable(): Watchable = watched
    }

    private companion object {
        const val CLOSE_ROUNDS = 3
        const val REGISTER_ROUNDS = 8
        const val REMOVED_DIRECTORIES = 400
        const val FIRST_POLL_MS = 2_000L
        const val CLOSE_TIMEOUT_MS = 10_000L
        const val NANOS_PER_MILLI = 1_000_000L
        const val CHANGE_TIMEOUT_MS = 15_000L
        const val CHANGE_POLL_MS = 50L
    }
}
