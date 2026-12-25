package app.simplecloud.serverhost.runtime.process

import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Path

/**
 * What the serverhost saves about every process it starts, so it can find and control the process again after a
 * restart (see [ProcessRecords]).
 *
 * @property workingDirectory `null` only in records written by very old serverhost versions
 */
data class ProcessRecord(
    val name: String,
    val host: DeploymentType,
    val ref: ProcessRef,
    val workingDirectory: Path?,
)

// The YAML keys are the ones server deployments have always written, so processes started by earlier versions are
// recovered after an update.
private const val NAME = "nice-id"
private const val HOST = "deployment-type"
private const val WORKING_DIRECTORY = "server-dir"
private const val PROCESS_ID = "process-id"
private const val CONTAINER_ID = "container-id"
private const val START_TIME = "start-time"
private const val RECORDED = "deployed"
private const val SHORT_CONTAINER_ID_LENGTH = 12

fun ConfigurationNode.writeProcessRecord(record: ProcessRecord) {
    node(NAME).set(record.name)
    node(HOST).set(record.host.name)
    node(WORKING_DIRECTORY).set(record.workingDirectory?.toString())
    // A PID is stored as a number, as earlier versions stored it, so they can read it. A container ID is always stored
    // as a string: one of only digits, read back as a number, would lose its leading zeros.
    when (record.host) {
        DeploymentType.LOCAL -> node(PROCESS_ID).set(record.ref.id.toLong())
        DeploymentType.DOCKER -> writeContainerIds(record.ref.id)
    }
    node(START_TIME).set(record.ref.startedAt)
    node(RECORDED).set(true)
}

// Workflows name a server's process by `runtime.process-id` (the bundled cleanup names its log archive folder by it),
// so a container gets one too: its short ID, as `docker ps` shows it. Recovery reads the full ID.
private fun ConfigurationNode.writeContainerIds(containerId: String) {
    node(CONTAINER_ID).set(containerId)
    node(PROCESS_ID).set(containerId.take(SHORT_CONTAINER_ID_LENGTH))
}

/**
 * Writes the host and working directory of a process that is about to start, for callers that keep more data in the
 * record's file and need them earlier (the start workflows of servers read them). [writeProcessRecord] writes them
 * again, to the same values, once the process runs.
 */
fun ConfigurationNode.writeHostAndWorkingDirectory(host: DeploymentType, workingDirectory: Path) {
    node(HOST).set(host.name)
    node(WORKING_DIRECTORY).set(workingDirectory.toString())
}

/**
 * Whether a process was started and recorded; a node without a record belongs to a start that never got that far.
 */
fun ConfigurationNode.hasProcessRecord(): Boolean = hasChild(RECORDED)

/**
 * Whether the record has `process-id`, which serverhosts before the short container ID didn't write for containers.
 * [writeProcessRecord] writes it.
 */
fun ConfigurationNode.hasProcessId(): Boolean = hasChild(PROCESS_ID)

/**
 * @param defaultHost the host of records that don't name one (written by older versions)
 */
fun ConfigurationNode.readProcessRecord(defaultHost: DeploymentType): ProcessRecord {
    val storedHost = node(HOST).string
    val host = when (storedHost) {
        null -> defaultHost
        else -> DeploymentType.valueOf(storedHost)
    }
    require(hasChild(START_TIME)) { "Missing $START_TIME in process record" }
    val startedAt = node(START_TIME).long
    val idKey = processIdKey(host)
    val id = requireNotNull(node(idKey).string) { "Missing $idKey in process record" }
    val ref = ProcessRef(id, startedAt)
    val name = requireNotNull(node(NAME).string) { "Missing $NAME in process record" }
    val workingDirectory = readWorkingDirectory()
    return ProcessRecord(name, host, ref, workingDirectory)
}

// Each host's process ID has its own key.
private fun processIdKey(host: DeploymentType): String = when (host) {
    DeploymentType.LOCAL -> PROCESS_ID
    DeploymentType.DOCKER -> CONTAINER_ID
}

/**
 * Reads the working directory, which callers may write before the process record (servers do, for their start
 * workflows); `null` if there is none.
 */
fun ConfigurationNode.readWorkingDirectory(): Path? {
    val storedWorkingDirectory = node(WORKING_DIRECTORY).string
    return when (storedWorkingDirectory) {
        null -> null
        else -> Path.of(storedWorkingDirectory)
    }
}
