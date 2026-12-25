package app.simplecloud.serverhost.runtime.process.docker

import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.process.RunningProcess
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import java.util.concurrent.CompletableFuture

/**
 * A process in a Docker container. Create it with [startWatching] or [createExited].
 */
internal class DockerContainer private constructor(
    private val name: String,
    override val ref: ProcessRef,
    private val cli: DockerCli,
) : RunningProcess {

    override val exit: CompletableFuture<Int?> = CompletableFuture()

    override fun stop(): Boolean {
        logger.info("Stopping $name (container: ${ref.id})")
        cli.stop(ref.id)
        return true
    }

    override fun remove() = cli.stopAndRemove(ref.id)

    // If `docker wait` fails, [exit] stays incomplete: the container may still be running, so the server stays tracked
    // instead of being cleaned up, until the next serverhost start recovers it again.
    private fun launchExitWatcher(dispatcher: CoroutineDispatcher) {
        logger.info("Starting container watcher for $name with container ID ${ref.id}")
        CoroutineScope(dispatcher).launch {
            val exitCode = cli.waitForExit(ref.id)
            when (exitCode) {
                null -> logger.warn("Container watcher stopped for $name with container ID ${ref.id}")

                else -> {
                    logger.info("Container ${ref.id} of $name stopped with exit code $exitCode")
                    exit.complete(exitCode)
                }
            }
        }
    }

    companion object {
        private val logger = LogManager.getLogger(DockerContainer::class.java)

        /**
         * Starts watching a running container on [dispatcher]; [exit] completes when `docker wait` returns.
         */
        fun startWatching(
            name: String,
            ref: ProcessRef,
            cli: DockerCli,
            dispatcher: CoroutineDispatcher,
        ): DockerContainer {
            val container = DockerContainer(name, ref, cli)
            container.launchExitWatcher(dispatcher)
            return container
        }

        /**
         * Creates a container that has exited already, without an exit code.
         */
        fun createExited(name: String, ref: ProcessRef, cli: DockerCli): DockerContainer {
            val container = DockerContainer(name, ref, cli)
            container.exit.complete(null)
            return container
        }
    }
}
