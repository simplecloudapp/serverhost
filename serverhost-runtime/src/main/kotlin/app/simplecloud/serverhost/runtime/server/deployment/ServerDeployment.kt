package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.process.ProcessHost
import app.simplecloud.serverhost.runtime.process.ProcessRecord
import app.simplecloud.serverhost.runtime.process.RunningProcess
import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.deployment.port.ServerPortAllocator
import app.simplecloud.serverhost.runtime.server.deployment.wrapper.ServerStartWrapper
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurateException
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * One server started by the controller: allocates its ports, runs its start workflows, downloads and places its files,
 * starts it on [host], and cleans up (placed files, stop workflows, cache entry, ports, events) once it exits. The host
 * decides where it runs.
 */
class ServerDeployment(
    val serverId: String,
    val niceId: String,
    private val host: ProcessHost,
    private val context: ServerDeploymentContext,
    private val cleanupDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val exit = CompletableFuture<Unit>()
    private val deployed = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private val cleanupStarted = AtomicBoolean(false)
    private val process = AtomicReference<RunningProcess?>(null)
    private val startInformation = AtomicReference<StartServerInformation?>(null)
    private val recoveredPorts = AtomicReference<Set<Int>>(emptySet())
    private val currentServerDirectory = AtomicReference<Path?>(null)

    private val portAllocator = ServerPortAllocator(context.ports.defaultRange, context.ports.finder, serverId)
    private val workflows = ServerWorkflows(serverId, host.type, context, portAllocator)

    /**
     * The directory the server runs in, once [deploy] has created it.
     */
    val serverDirectory: Path?
        get() = currentServerDirectory.get()

    /**
     * Completes when the deployment is over. The cache entry, ports and cleanup-complete event follow right after.
     */
    fun onExit(): CompletableFuture<Unit> = exit

    /**
     * Deploys the server. Returns `false` if it could not be started; the deployment is cleaned up in that case.
     */
    @Synchronized
    @Suppress("TooGenericExceptionCaught") // Throwable: even an Error must not leave the deployment behind
    fun deploy(request: StartServerRequest): Boolean {
        check(deployed.compareAndSet(false, true)) { "Server is already deployed" }
        try {
            launch(request)
            return true
        } catch (failure: Throwable) {
            logger.error("Failed to deploy server $niceId: ${failure.message}", failure)
            val reason = ServerStartFailure.determineReason(failure)
            val running = process.get()
            when (running) {
                null -> reportStoppedAndCleanUp(crashed = true, reason = reason)
                else -> stopUntrackedProcess(running, reason)
            }
            return false
        }
    }

    /**
     * Stops the server. A stop requested before its process has started is applied right after the start.
     */
    fun stop() {
        if (!deployed.get()) {
            logger.warn("Cannot stop server $niceId: server is not deployed")
            return
        }

        // Set before reading `process`, so a launch that sets `process` right now still sees the request. Whichever of
        // the two resets the flag first stops the process, so it is stopped exactly once.
        stopRequested.set(true)
        val running = process.get()
        when {
            running == null -> logger.info("Stop requested for server $niceId before its process started; deferring")
            stopRequested.compareAndSet(true, false) -> stopProcess(running)
            else -> Unit
        }
    }

    /**
     * Takes over a server started before this serverhost restarted: its process, recovered by the host from its
     * [record], and its recorded ports. Its cache entry names the files placed into its server directory.
     */
    fun recover(record: ProcessRecord, running: RunningProcess, ports: Set<Int>) {
        currentServerDirectory.set(record.workingDirectory)
        recoveredPorts.set(ports)
        deployed.set(true)

        process.set(running)
        cleanUpOnExit(running)
    }

    @Suppress("TooGenericExceptionCaught") // every failure of these steps is reported with the step's reason
    private fun launch(request: StartServerRequest) {
        val information = try {
            portAllocator.allocate(request)
        } catch (exception: Exception) {
            val message = "Failed to allocate ports for server $niceId"
            throw ServerStartFailure(ServerStartFailure.PORT_ALLOCATION_FAILED, message, exception)
        }
        startInformation.set(information)

        val directory = context.directories.resolveServerDirectory(information)
        val deploymentInformation = try {
            workflows.runStartWorkflows(information, directory)
        } catch (exception: Exception) {
            throw ServerStartFailure(ServerStartFailure.PREPARE_FAILED, "Failed to prepare server $niceId", exception)
        }

        Files.createDirectories(directory)
        currentServerDirectory.set(directory)

        logger.info("Starting server $niceId on port ${information.port} (${host.type})")
        context.events.publishStarting(request.serverId, information.port)

        val baseConfig = request.baseConfig()
        val tools = context.launchTools
        val serverFile = tools.fileDownloader.downloadIntoCache(context.directories.cachePath, baseConfig)
        val spec = tools.launchSpecBuilder.buildLaunchSpec(
            niceId,
            information,
            directory,
            serverFile,
            deploymentInformation,
        )

        // Last before the start, so a failing step before leaves no files behind. Each file is recorded in the cache
        // entry before it is placed, so cleanup removes it, also a partly written one, if placing it or a later step
        // fails. The start can take minutes (image pull), and a recovery after the serverhost stopped meanwhile finds
        // the files in the entry too.
        val serverFileName = ServerFiles.nameToPlaceUnlessAlreadyThere(serverFile, directory)
        val placedFiles = listOfNotNull(serverFileName) + serverFile.libraries.keys
        context.cache.savePlacedFiles(serverId, placedFiles)
        if (serverFileName != null) {
            ServerFiles.placeServerFile(serverFile, directory)
        }
        ServerFiles.placeLibraries(serverFile, directory)
        context.cache.savePlacedFiles(serverId, placedFiles + ServerStartWrapper.FILE_NAME)
        tools.startWrapper.extractAndCopyInto(directory, host.platform)

        val running = host.start(spec)
        process.set(running)
        val record = ProcessRecord(niceId, host.type, running.ref, directory)
        context.cache.saveStartedProcess(serverId, record)

        cleanUpOnExit(running)
        logger.info("Deployed server $niceId (${running.ref})")

        if (stopRequested.compareAndSet(true, false)) {
            logger.info("Applying deferred stop for server $niceId")
            stopProcess(running)
        }
    }

    // A process that started but can't be tracked (e.g. its cache entry couldn't be written) would run untracked after
    // a serverhost restart, so it is stopped. Cleanup waits for it to exit, so stop workflows and port release never
    // run while it is still shutting down.
    @Suppress("TooGenericExceptionCaught") // a stop that failed in any way leaves the process to exit on its own
    private fun stopUntrackedProcess(running: RunningProcess, reason: String) {
        logger.warn("Stopping server $niceId because it started but can't be tracked")
        running.exit.whenComplete { _, _ -> reportStoppedAndCleanUp(crashed = true, reason = reason) }
        val alreadyExited = try {
            !running.stop()
        } catch (exception: Exception) {
            // It may still be running, so cleanup keeps waiting for its exit.
            logger.error("Failed to stop server $niceId", exception)
            false
        }
        if (alreadyExited) reportStoppedAndCleanUp(crashed = true, reason = reason)
    }

    private fun cleanUpOnExit(running: RunningProcess) {
        logger.info("Watching server $niceId with ID $serverId (${running.ref})")
        running.exit.whenComplete { exitCode, _ ->
            logger.info("Process exited for server $niceId with ID $serverId")
            val crashed = exitCode != null && exitCode != 0
            reportStoppedAndCleanUp(crashed = crashed)
        }
    }

    private fun stopProcess(running: RunningProcess) {
        logger.info("Stopping server $niceId (${running.ref})")
        if (!running.stop()) {
            logger.warn("Cannot stop server $niceId: process is not alive")
            reportStoppedAndCleanUp(crashed = false, reason = PROCESS_ALREADY_EXITED)
        }
    }

    // Publishes the stopped event, then removes the host's resources and the placed files and runs the stop workflows
    // in the background. Only the first call cleans up.
    private fun reportStoppedAndCleanUp(crashed: Boolean, reason: String = UNKNOWN_REASON) {
        if (!cleanupStarted.compareAndSet(false, true)) {
            logger.debug("Cleanup already started for server $serverId, ignoring duplicate trigger")
            return
        }

        logger.info("Sending stopped event and starting cleanup for server $niceId with ID $serverId")
        context.events.publishStopped(serverId, crashed = crashed, reason = reason)

        CoroutineScope(cleanupDispatcher).launch {
            val cleanedUp = removeHostResourcesAndRunStopWorkflows()
            finishCleanUp(cleanedUp)
        }
    }

    // Removes what the host created for the process, such as a Docker container, then deletes the placed files and runs
    // the stop workflows. Returns whether the stop workflows succeeded.
    @Suppress("TooGenericExceptionCaught") // a failed cleanup step still finishes the cleanup
    private fun removeHostResourcesAndRunStopWorkflows(): Boolean = try {
        process.get()?.remove()
        val directory = currentServerDirectory.get()
        val deploymentEntry = loadDeploymentEntry(context.cache, serverId, directory)
        when (deploymentEntry) {
            null -> false
            else -> deletePlacedFilesAndRunStopWorkflows(workflows, directory, deploymentEntry)
        }
    } catch (exception: Exception) {
        logger.error("Error during cleanup for server $serverId", exception)
        false
    }

    // Ends the deployment, deletes its cache entry, releases its ports and publishes the cleanup-complete event.
    // Runs once: `cleanupStarted` lets only the first cleanup through.
    @Suppress("TooGenericExceptionCaught") // a cache entry that can't be deleted must not keep the ports reserved
    private fun finishCleanUp(cleanedUp: Boolean) {
        deployed.set(false)
        process.set(null)
        exit.complete(Unit)

        try {
            context.cache.delete(serverId)
        } catch (exception: Exception) {
            logger.warn("Failed to delete deployment cache for server $serverId", exception)
        }

        // Read now: start workflows may have allocated more dynamic ports after the start allocation.
        val information = startInformation.get()
        val heldPorts = when (information) {
            null -> recoveredPorts.get()
            else -> information.allocatedPorts
        }
        // Only the ports this server owns: a port it shared with another server after a restart stays with that one.
        context.ports.finder.releasePorts(heldPorts, serverId)

        context.events.publishCleanupComplete(serverId)
        logger.info("Cleanup finalization completed for server $niceId with ID $serverId (success=$cleanedUp)")
    }

    private companion object {
        private val logger = LogManager.getLogger(ServerDeployment::class.java)
        private const val PROCESS_ALREADY_EXITED = "PROCESS_ALREADY_EXITED"
        private const val UNKNOWN_REASON = "UNKNOWN"
    }
}

private val cleanupLogger = LogManager.getLogger(ServerDeployment::class.java)

/**
 * The deployment entry of server [serverId], or null if it can't be read, which is logged. The entry is the only
 * record of the files placed into [directory] and of the stop workflows, so neither can run without it.
 */
private fun loadDeploymentEntry(
    cache: DeploymentInformationCache,
    serverId: String,
    directory: Path?,
): ConfigurationNode? = try {
    cache.get(serverId)
} catch (exception: ConfigurateException) {
    val leftBehind = directory?.toString() ?: "its server directory"
    cleanupLogger.error(
        "The deployment entry of server {} can't be read; its placed files and stop workflows are skipped, and {} " +
            "may be left behind: {}",
        serverId,
        leftBehind,
        exception.message,
    )
    null
}

// Returns whether the stop workflows succeeded.
private fun deletePlacedFilesAndRunStopWorkflows(
    workflows: ServerWorkflows,
    directory: Path?,
    deploymentEntry: ConfigurationNode,
): Boolean {
    // Before the stop workflows, so they only see the server's own files.
    val placedFiles = deploymentEntry.readPlacedFiles()
    if (directory != null) ServerFiles.deletePlacedFiles(directory, placedFiles)
    return workflows.runStopWorkflows(deploymentEntry)
}
