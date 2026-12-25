package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.process.ProcessRecord
import app.simplecloud.serverhost.runtime.process.ProcessRecords
import app.simplecloud.serverhost.runtime.process.hasProcessId
import app.simplecloud.serverhost.runtime.process.writeProcessRecord
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.io.IOException
import java.nio.file.Path

/**
 * The servers' deployment information: each server's [ProcessRecord] plus everything workflows need, in
 * `<cache>/deployment/<server id>.yml`. Loaded entries always point `cache-dir` at the current cache directory.
 *
 * @param cachePath the serverhost cache
 */
class DeploymentInformationCache(private val cachePath: Path) {

    private val records = ProcessRecords(cachePath.resolve("deployment"))

    fun save(serverId: String, configurationNode: ConfigurationNode) = records.save(serverId, configurationNode)

    fun get(serverId: String): ConfigurationNode {
        val entry = records.load(serverId)
        setCacheDirectory(entry)
        return entry
    }

    fun delete(serverId: String) = records.delete(serverId)

    fun loadAll(): Map<String, ConfigurationNode> {
        val entries = records.loadAll()
        for (entry in entries.values) {
            setCacheDirectory(entry)
        }
        return entries
    }

    /**
     * Adds the files placed into a server's directory to its entry, so they are removed after a serverhost restart
     * too, even if the serverhost stopped before the server's process was recorded.
     */
    fun savePlacedFiles(serverId: String, placedFiles: List<String>) {
        val entry = get(serverId)
        entry.writePlacedFiles(placedFiles)
        save(serverId, entry)
    }

    /**
     * Adds the process record of a started server to its entry, so the server is recovered after a serverhost
     * restart, and sets its `start-failed` to false, as its process has started.
     */
    fun saveStartedProcess(serverId: String, record: ProcessRecord) {
        val entry = get(serverId)
        entry.writeProcessRecord(record)
        entry.node(START_FAILED).set(false)
        save(serverId, entry)
    }

    /**
     * Writes the values that an earlier serverhost didn't write into the entry of a recovered server: the record again
     * if it lacks `process-id`, as it did for containers, and `start-failed` as false, as a recovered server's process
     * has started. The bundled cleanup names its log archive folder by `runtime.process-id`, and a user's stop step
     * may be guarded by `runtime.start-failed`. If saving fails, the failure is logged, and the stop workflows see the
     * template's text instead, such as a folder named `<nice-id>-{{ runtime.process-id }}`.
     */
    fun saveValuesMissingFromOlderEntry(serverId: String, record: ProcessRecord) {
        try {
            val entry = get(serverId)
            val missingProcessId = !entry.hasProcessId()
            val missingStartFailed = !entry.hasChild(START_FAILED)
            if (missingProcessId) {
                entry.writeProcessRecord(record)
            }
            if (missingStartFailed) {
                entry.node(START_FAILED).set(false)
            }
            if (missingProcessId || missingStartFailed) {
                save(serverId, entry)
            }
        } catch (exception: IOException) {
            logger.warn("Failed to save the values missing from the recovered deployment $serverId", exception)
        }
    }

    private fun setCacheDirectory(entry: ConfigurationNode) {
        entry.node("cache-dir").set(cachePath.toString())
    }
}

private val logger = LogManager.getLogger(DeploymentInformationCache::class.java)

/**
 * `runtime.start-failed` in workflows: true in a server's entry until its process has started and its record is saved.
 */
internal const val START_FAILED = "start-failed"
