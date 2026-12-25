package app.simplecloud.serverhost.workflows.repository

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.apache.logging.log4j.LogManager
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.isDirectory

private val logger = LogManager.getLogger(DirectoryTreeWatcher::class.java)

/**
 * Watches [directory] and every directory below it, also ones created or moved in later, and passes to [onChange]
 * each path at or below which something was created, modified or deleted. When the watch service lost events, it
 * passes [directory] itself. It keeps the watch service and its event loop out of [WorkflowRepository], which only
 * reads the files. The event loop runs in [scope] on [ioDispatcher] under its own supervisor job, so not even an
 * unexpected failure of it cancels [scope].
 */
internal class DirectoryTreeWatcher(
    private val directory: Path,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val onChange: (Path) -> Unit,
) {

    // Opened by the first watch, released by close.
    private val watch = AtomicReference<Watch?>(null)

    /**
     * Starts watching on the first call, and registers [directory] and the directories below it. A later call only
     * registers directories again. Calls must not overlap: the one production caller, [WorkflowRepository.loadAndWatch],
     * runs once when the runtime starts.
     */
    fun watch() {
        val current = currentOrNewWatch()
        current.registerTree(directory)
    }

    /**
     * Stops watching: stops the event loop, cancels the watch keys and closes the watch service. A later [watch] opens
     * a new one.
     */
    fun close() {
        val current = watch.getAndSet(null) ?: return
        current.job.cancel()
        try {
            current.cancelKeysAndClose()
        } catch (error: IOException) {
            logger.error("Error closing watch service: {}", error.message)
        }
    }

    // The open watch; the first call opens it and starts handling its events.
    private fun currentOrNewWatch(): Watch {
        val current = watch.get()
        if (current != null) {
            return current
        }
        val opened = Watch(FileSystems.getDefault().newWatchService(), SupervisorJob(scope.coroutineContext[Job]))
        watch.set(opened)
        scope.launch(opened.job + ioDispatcher) { handleEvents(opened) }
        return opened
    }

    private suspend fun handleEvents(current: Watch) {
        try {
            while (currentCoroutineContext().isActive) {
                val key = runInterruptible { current.service.take() }
                for (event in key.pollEvents()) {
                    handleEventLoggingFailure(current, key, event)
                }
                key.reset()
            }
        } catch (_: ClosedWatchServiceException) {
            logger.debug("Watch service of {} closed", directory)
        }
    }

    @Suppress("TooGenericExceptionCaught") // one change that can't be handled must not stop the watcher
    private fun handleEventLoggingFailure(current: Watch, key: WatchKey, event: WatchEvent<*>) {
        try {
            handleEvent(current, key, event)
        } catch (error: Exception) {
            logger.error("Could not handle the change of {} in {}", event.context(), directory, error)
        }
    }

    /**
     * Handles one event of [key] with the open watch, as the event loop does; internal for tests, which can't make a
     * watch service lose events. Call it after [watch].
     */
    internal fun handleEvent(key: WatchKey, event: WatchEvent<*>) {
        val current = checkNotNull(watch.get()) { "Not watching" }
        handleEvent(current, key, event)
    }

    private fun handleEvent(current: Watch, key: WatchKey, event: WatchEvent<*>) {
        when (event.kind()) {
            StandardWatchEventKinds.OVERFLOW -> handleLostEvents(current)
            else -> handleChange(current, changedPath(key, event), event.kind())
        }
    }

    private fun changedPath(key: WatchKey, event: WatchEvent<*>): Path {
        val watchedDirectory = key.watchable() as Path
        val name = event.context() as Path
        return watchedDirectory.resolve(name)
    }

    private fun handleChange(current: Watch, changedPath: Path, kind: WatchEvent.Kind<*>) {
        logger.info("Detected change in {} ({})", changedPath, kind.name())
        // A created directory may have been moved in with files and directories below it.
        val createdDirectory = kind == StandardWatchEventKinds.ENTRY_CREATE && changedPath.isDirectory()
        if (createdDirectory) {
            current.registerTree(changedPath)
        }
        onChange(changedPath)
    }

    // Directories created meanwhile may not be registered yet, and any file may have changed.
    private fun handleLostEvents(current: Watch) {
        logger.warn("The watch service of {} lost events; reading everything below it again", directory)
        current.registerTree(directory)
        onChange(directory)
    }

    /**
     * The open watch service, the supervisor job of the event loop handling its events, and the keys registered with
     * the service, by the identity of their directory (see [readDirectoryIdentity]).
     *
     * The JDK's polling watch service (macOS; Linux uses inotify) deadlocks when it meets a key it already has while
     * its poll thread cancels that key because the key's directory disappeared: registering holds the service's map of
     * keys and waits for the key, while the poll holds the key and waits for the map. Cancelling a key takes the two
     * one after the other. So this class cancels a directory's earlier key before it registers the directory, and the
     * service never meets a key it already has: not for a directory that is registered again after lost events, nor
     * for a renamed one, whose earlier key would keep the old path. For the same reason the keys are cancelled before
     * the service is closed. Registering and closing hold this object's lock, so no key is registered between the two.
     */
    private class Watch(val service: WatchService, val job: Job) {

        // Only read and replaced under this object's lock.
        private val keysByDirectory = AtomicReference<Map<String, WatchKey>>(emptyMap())

        /** Registers [root] and every directory below it. */
        fun registerTree(root: Path) {
            try {
                Files.walk(root).use { paths ->
                    for (path in paths) {
                        if (path.isDirectory()) {
                            registerDirectoryLoggingFailure(path)
                        }
                    }
                }
            } catch (error: IOException) {
                logger.error("Could not register the watcher for the directories below {}: {}", root, error.message)
            } catch (error: UncheckedIOException) {
                logger.error("Could not register the watcher for the directories below {}: {}", root, error.message)
            }
        }

        @Synchronized
        fun cancelKeysAndClose() {
            for (key in keysByDirectory.get().values) {
                key.cancel()
            }
            keysByDirectory.set(emptyMap())
            service.close()
        }

        @Synchronized
        private fun registerDirectoryLoggingFailure(path: Path) {
            try {
                val directory = readDirectoryIdentity(path)
                val keptKeys = cancelOutdatedKeys(directory)
                val key = path.register(
                    service,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_DELETE,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                )
                keysByDirectory.set(keptKeys + (directory to key))
                logger.debug("Registered watcher for directory: {}", path)
            } catch (error: IOException) {
                logger.error("Failed to register watcher for directory {}: {}", path, error.message)
            }
        }

        // The directory's file key as text: on Unix its device and inode, which a rename keeps. A file system without
        // file keys identifies the directory by its path.
        private fun readDirectoryIdentity(path: Path): String {
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java)
            val fileKey: String? = attributes.fileKey()?.toString()
            return fileKey ?: path.toString()
        }

        // Cancels the earlier key of [directory], and the keys the service already cancelled, as it does for a
        // directory that disappeared, so that the map doesn't grow with every directory that comes and goes. Returns
        // the other keys.
        private fun cancelOutdatedKeys(directory: String): Map<String, WatchKey> {
            val registeredKeys = keysByDirectory.get()
            val outdatedKeys = registeredKeys.filter { (registeredDirectory, key) ->
                registeredDirectory == directory || !key.isValid
            }
            for (key in outdatedKeys.values) {
                key.cancel()
            }
            return registeredKeys - outdatedKeys.keys
        }
    }
}
