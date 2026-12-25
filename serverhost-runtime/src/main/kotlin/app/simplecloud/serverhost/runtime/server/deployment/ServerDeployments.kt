package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.ProcessHost
import app.simplecloud.serverhost.runtime.process.ProcessRecord
import app.simplecloud.serverhost.runtime.process.RunningProcess
import app.simplecloud.serverhost.runtime.process.hasProcessRecord
import app.simplecloud.serverhost.runtime.process.readProcessRecord
import app.simplecloud.serverhost.runtime.process.readWorkingDirectory
import app.simplecloud.serverhost.runtime.server.deployment.port.readAllocatedPorts
import app.simplecloud.serverhost.runtime.server.niceId
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The server deployments of this serverhost: creates new ones, finds running ones and recovers the ones that were
 * running before a restart. New starts use the host of the [configuredType]; recovered processes keep the host they
 * were started on, and are stopped if that isn't the configured one.
 *
 * @param hosts every host by its type, including the one of [configuredType]
 */
class ServerDeployments(
    private val context: ServerDeploymentContext,
    private val configuredType: DeploymentType,
    private val hosts: Map<DeploymentType, ProcessHost>,
) {

    private val deployments = CopyOnWriteArrayList<ServerDeployment>()
    private val configuredHost = hosts.getValue(configuredType)

    @Synchronized
    fun create(request: StartServerRequest): ServerDeployment {
        val niceId = request.niceId
        require(deployments.none { it.serverId == request.serverId }) {
            "A deployment with serverId ${request.serverId} already exists"
        }
        require(deployments.none { it.niceId == niceId }) { "A deployment with niceId $niceId already exists" }

        val deployment = ServerDeployment(request.serverId, niceId, configuredHost, context)
        addUntilExit(deployment)
        return deployment
    }

    fun get(serverId: String): ServerDeployment? = deployments.firstOrNull { it.serverId == serverId }

    fun listAll(): List<ServerDeployment> = deployments.toList()

    /**
     * Takes over the servers recorded in the deployment cache. Entries that can't be recovered are deleted and their
     * ports released; deployments on a host other than the configured one are stopped.
     *
     * Every recovered process is taken over, even if its cache entry claims a port another one claims too, so no
     * running server is left untracked. Running processes claim their ports first, newer ones before older ones, so
     * the cleanup of a process that exited can't release a port a running server still uses.
     */
    fun recoverAll() {
        val cacheEntries = context.cache.loadAll()
        val recoverableEntries = buildList {
            for ((serverId, cacheEntry) in cacheEntries) {
                val entry = readRecoverableEntryOrDelete(serverId, cacheEntry)
                if (entry != null) add(entry)
            }
        }
        val recoveredProcesses = buildList {
            for (entry in recoverableEntries) {
                val recovered = recoverProcessOrDiscard(entry)
                if (recovered != null) add(recovered)
            }
        }
        val processesInClaimOrder = recoveredProcesses.sortedWith(RUNNING_AND_NEWEST_FIRST)
        for (recovered in processesInClaimOrder) {
            takeOverOrDiscard(recovered)
        }
    }

    @Suppress("TooGenericExceptionCaught") // an entry whose process can't be recovered is discarded
    private fun recoverProcessOrDiscard(entry: RecoverableEntry): RecoveredProcess? {
        return try {
            val record = entry.cacheEntry.readProcessRecord(defaultHost = configuredType)
            val running = hosts.getValue(record.host).recover(record.name, record.ref)
            context.cache.saveValuesMissingFromOlderEntry(entry.serverId, record)
            RecoveredProcess(entry, record, running)
        } catch (exception: Exception) {
            logger.error("Failed to load existing deployment for serverId ${entry.serverId}", exception)
            deleteStaleEntry(entry.serverId)
            null
        }
    }

    @Suppress("TooGenericExceptionCaught") // a process that can't be taken over, for whatever reason, is discarded
    private fun takeOverOrDiscard(recovered: RecoveredProcess) {
        val serverId = recovered.entry.serverId
        try {
            val portsOfOthers = context.ports.finder.reservePorts(recovered.entry.ports, serverId)
            if (portsOfOthers.isNotEmpty()) {
                logger.warn("Cached deployment $serverId shares the ports $portsOfOthers with another deployment")
            }
            takeOver(recovered)
        } catch (exception: Exception) {
            context.ports.finder.releasePorts(recovered.entry.ports, serverId)
            logger.error("Failed to load existing deployment for serverId $serverId", exception)
            deleteStaleEntry(serverId)
        }
    }

    @Suppress("TooGenericExceptionCaught") // a stale entry that can't be deleted is tried again on the next restart
    private fun deleteStaleEntry(serverId: String) {
        try {
            context.cache.delete(serverId)
        } catch (exception: Exception) {
            logger.warn("Failed to delete stale deployment cache for serverId $serverId", exception)
        }
    }

    // An entry without a process record belongs to a start that never got that far; the files it placed are deleted
    // with it.
    @Suppress("TooGenericExceptionCaught") // an entry whose ports can't be read can't be recovered
    private fun readRecoverableEntryOrDelete(serverId: String, cacheEntry: ConfigurationNode): RecoverableEntry? {
        if (!cacheEntry.hasProcessRecord()) {
            deletePlacedFilesOfUnstartedEntry(serverId, cacheEntry)
            deleteStaleEntry(serverId)
            return null
        }
        return try {
            val ports = cacheEntry.readAllocatedPorts()
            RecoverableEntry(serverId, cacheEntry, ports)
        } catch (exception: Exception) {
            logger.error("Failed to read allocated ports for serverId $serverId", exception)
            deleteStaleEntry(serverId)
            null
        }
    }

    @Suppress("TooGenericExceptionCaught") // placed files that can't be read must not keep the entry from being deleted
    private fun deletePlacedFilesOfUnstartedEntry(serverId: String, cacheEntry: ConfigurationNode) {
        try {
            val serverDirectory = cacheEntry.readWorkingDirectory() ?: return
            val placedFiles = cacheEntry.readPlacedFiles()
            ServerFiles.deletePlacedFiles(serverDirectory, placedFiles)
        } catch (exception: Exception) {
            logger.warn("Failed to remove the placed files of unstarted deployment $serverId", exception)
        }
    }

    private fun takeOver(recovered: RecoveredProcess) {
        val (entry, record, running) = recovered
        val host = hosts.getValue(record.host)
        val deployment = ServerDeployment(entry.serverId, record.name, host, context)
        deployment.recover(record, running, entry.ports.toSet())
        addUntilExit(deployment)

        if (record.host != configuredType) {
            val serverId = entry.serverId
            val type = record.host
            logger.info("Stopping existing deployment for server $serverId with non-default deployment type $type")
            deployment.stop()
        }
    }

    private fun addUntilExit(deployment: ServerDeployment) {
        deployments.add(deployment)
        deployment.onExit().whenComplete { _, _ ->
            deployments.remove(deployment)
        }
    }

    private data class RecoverableEntry(
        val serverId: String,
        val cacheEntry: ConfigurationNode,
        val ports: List<Int>,
    )

    private data class RecoveredProcess(
        val entry: RecoverableEntry,
        val record: ProcessRecord,
        val running: RunningProcess,
    )

    private companion object {
        private val logger = LogManager.getLogger(ServerDeployments::class.java)

        // Running processes claim their ports first, newer ones before older ones (see recoverAll).
        private val RUNNING_AND_NEWEST_FIRST = compareByDescending<RecoveredProcess> { !it.running.exit.isDone }
            .thenByDescending { it.record.ref.startedAt }
    }
}
