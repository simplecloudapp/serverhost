package app.simplecloud.serverhost.runtime.process.docker

import app.simplecloud.serverhost.runtime.SERVER_INTERNAL_DIRECTORY
import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.LaunchFailure
import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.Platform
import app.simplecloud.serverhost.runtime.process.ProcessHost
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.process.RunningProcess
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.apache.logging.log4j.LogManager
import java.io.IOException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Runs processes in Linux Docker containers named `simplecloud-<name>`, with the working directory mounted at
 * `/server` and used as the container's working directory. The image provides the program's runtime (see
 * [DockerRunCommand.selectImage]); the program's command runs as it is, so its files must be in the working directory.
 * The [ProcessRef.id] of its processes is the container ID.
 *
 * Containers run as [serverhostUser], so the files they write into the server directory belong to the serverhost and
 * it can delete them. Under rootless Docker they run as the image's root instead, which that Docker maps to the user
 * running it; a container running as another user there couldn't write into the server directory. The host asks
 * `docker info` once, at the first start, and keeps the answer.
 *
 * @param watcherDispatcher runs the `docker wait` watchers
 * @param serverhostUser the user and group of this serverhost process
 */
class DockerHost internal constructor(
    private val cli: DockerCli = DockerCli(),
    private val watcherDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val serverhostUser: ContainerUser = ContainerUser.ofThisProcess(),
) : ProcessHost {

    override val type = DeploymentType.DOCKER

    // Containers run the image's architecture variant for this machine.
    override val platform = Platform("linux", Platform.detectArchitecture())

    // Asked at the first start, not at construction, so a serverhost without Docker servers never runs `docker info`.
    private val rootlessCheckAtFirstStart = lazy { checkRootlessAndLogContainerUser(cli, serverhostUser) }

    override fun start(spec: LaunchSpec): RunningProcess {
        val image = DockerRunCommand.selectImage(spec.program.runtime)
        pullImageIfMissing(image)
        val rootlessCheck = rootlessCheckAtFirstStart.value
        val user = selectContainerUser(rootlessCheck, serverhostUser)

        logger.info("Starting Docker container for {} using image {}", spec.name, image)
        val containerId = runContainer(spec, image, user)
        logger.info("Started Docker container with ID: $containerId")
        val ref = ProcessRef(containerId, System.currentTimeMillis())
        return DockerContainer.startWatching(spec.name, ref, cli, watcherDispatcher)
    }

    override fun recover(name: String, ref: ProcessRef): RunningProcess {
        val state = cli.readState(ref.id)
        return when (state) {
            ContainerState.RUNNING -> recoverRunningContainer(name, ref)
            ContainerState.NOT_RUNNING -> recoverStoppedContainer(name, ref)
            ContainerState.UNKNOWN -> recoverContainerOfUnknownState(name, ref)
        }
    }

    private fun recoverRunningContainer(name: String, ref: ProcessRef): RunningProcess {
        val uptime = System.currentTimeMillis() - ref.startedAt
        logger.info("Container ${ref.id} of $name is still running (started ${uptime}ms ago)")
        return DockerContainer.startWatching(name, ref, cli, watcherDispatcher)
    }

    private fun recoverStoppedContainer(name: String, ref: ProcessRef): RunningProcess {
        logger.info("Container ${ref.id} of $name is not running anymore")
        return DockerContainer.createExited(name, ref, cli)
    }

    // Tracked as if it ran: if it does, cleaning up would remove the files of a running server. Its watcher's
    // `docker wait` then reports the exit, right away if the container has exited already. If Docker still can't be
    // reached, the wait fails too, and the server stays tracked until the next serverhost start recovers it again.
    private fun recoverContainerOfUnknownState(name: String, ref: ProcessRef): RunningProcess {
        logger.warn("Docker couldn't tell whether container ${ref.id} of $name runs; tracking it as running")
        return DockerContainer.startWatching(name, ref, cli, watcherDispatcher)
    }

    // Docker writes the ID of the container it created into the cidfile, also when `docker run` fails after creating
    // it, so the container this start created is known and removed if the start fails. The cidfile lies in the server
    // directory, which Docker must reach anyway to mount it; the system temp folder may be another one for Docker,
    // such as the private /tmp of a Docker CLI installed as a snap. The cidfile is deleted after the start either way,
    // and so is its `.simplecloud` folder if this start created it: the file browser refuses to compress, delete or
    // move a folder that contains one.
    private fun runContainer(spec: LaunchSpec, image: String, user: ContainerUser?): String {
        val cidFile = spec.workingDirectory.toAbsolutePath().resolve(CID_FILE_PATH)
        val internalDirectory = cidFile.parent
        val createsInternalDirectory = Files.notExists(internalDirectory)
        Files.createDirectories(internalDirectory)
        // Left by a start that was interrupted. Docker refuses to run while the cidfile exists, and deleting it makes
        // sure the ID read below is the one of this start's container.
        Files.deleteIfExists(cidFile)
        try {
            val runArguments = DockerRunCommand.build(spec, image, cidFile, user)
            val started = cli.runContainer(runArguments)
            val containerId = readContainerId(cidFile)
            return requireRunningOrRemove(spec.name, started, containerId)
        } finally {
            deleteCidFileLoggingFailure(cidFile, createsInternalDirectory)
        }
    }

    // Returns the ID of the container this start created if it runs. Otherwise stops and removes it, so a failed start
    // leaves nothing behind, and throws.
    private fun requireRunningOrRemove(name: String, started: Boolean, containerId: String?): String = when {
        containerId == null ->
            throw LaunchFailure(LaunchFailure.FAILED_TO_START, "Docker created no container for $name")

        !started -> stopRemoveAndFail(containerId, "Docker failed to start container $containerId of $name")

        else -> requireRunningStateOrRemove(name, containerId)
    }

    private fun requireRunningStateOrRemove(name: String, containerId: String): String {
        val state = cli.readState(containerId)
        return when (state) {
            ContainerState.RUNNING -> containerId

            ContainerState.NOT_RUNNING ->
                stopRemoveAndFail(containerId, "Container $containerId of $name is not running after its start")

            ContainerState.UNKNOWN -> stopRemoveAndFail(
                containerId,
                "Docker couldn't tell whether container $containerId of $name runs after its start",
            )
        }
    }

    private fun stopRemoveAndFail(containerId: String, message: String): Nothing {
        cli.stopAndRemove(containerId)
        throw LaunchFailure(LaunchFailure.FAILED_TO_START, message)
    }

    // `null` if docker created no container, so it wrote no cidfile.
    private fun readContainerId(cidFile: Path): String? {
        val containerId = when {
            Files.exists(cidFile) -> Files.readString(cidFile).trim()
            else -> ""
        }
        return containerId.ifEmpty { null }
    }

    private fun pullImageIfMissing(image: String) {
        if (cli.isImagePresent(image)) return
        logger.info("Docker image $image not found locally, pulling...")
        if (!cli.pull(image)) {
            throw LaunchFailure(LaunchFailure.IMAGE_NOT_AVAILABLE, "Failed to ensure Docker image $image is available")
        }
    }

    private companion object {
        // Relative to the server directory, in its `.simplecloud` folder, which holds the serverhost's own files.
        private val CID_FILE_PATH = Path.of(SERVER_INTERNAL_DIRECTORY, "docker-container-id")
    }
}

private val logger = LogManager.getLogger(DockerHost::class.java)

/**
 * Selects who a container runs as: `null`, the image's root, under rootless Docker, which maps it to the user running
 * Docker; otherwise [serverhostUser]. A check that can't tell falls back to [serverhostUser], which is right for
 * rootful Docker, the usual setup.
 */
internal fun selectContainerUser(rootlessCheck: RootlessCheck, serverhostUser: ContainerUser): ContainerUser? =
    when (rootlessCheck) {
        RootlessCheck.Rootless -> null
        RootlessCheck.NotRootless -> serverhostUser
        RootlessCheck.NoSecurityOptions -> serverhostUser
        is RootlessCheck.Failed -> serverhostUser
    }

// Runs `docker info` and logs who containers run as, which selectContainerUser then selects.
private fun checkRootlessAndLogContainerUser(cli: DockerCli, serverhostUser: ContainerUser): RootlessCheck {
    val check = cli.checkRootless()
    val serverhostUserIds = serverhostUser.formatForDocker()
    when (check) {
        RootlessCheck.Rootless -> logger.info("Docker runs rootless; containers run as the image's root")

        RootlessCheck.NotRootless -> logger.info("Containers run as {}", serverhostUserIds)

        RootlessCheck.NoSecurityOptions -> logger.warn(
            "docker info has no SecurityOptions, so it can't tell whether Docker runs rootless. Podman isn't " +
                "supported. Containers run as {}",
            serverhostUserIds,
        )

        is RootlessCheck.Failed -> logger.warn(
            "Failed to ask docker info whether Docker runs rootless ({}). Containers run as {}",
            check.reason,
            serverhostUserIds,
        )
    }
    return check
}

// A cleanup that fails must not fail a start whose container runs: the container would be left untracked, and its
// name would block later starts. Nor must it hide why a start failed.
private fun deleteCidFileLoggingFailure(cidFile: Path, deleteInternalDirectory: Boolean) {
    try {
        Files.deleteIfExists(cidFile)
        if (deleteInternalDirectory) deleteIfEmpty(cidFile.parent)
    } catch (exception: IOException) {
        logger.warn("Failed to delete the cidfile {} or its folder after the start: {}", cidFile, exception.message)
    }
}

// A folder that isn't empty anymore is kept: something other than this start wrote into it meanwhile.
private fun deleteIfEmpty(directory: Path) {
    try {
        Files.deleteIfExists(directory)
    } catch (_: DirectoryNotEmptyException) {
        logger.debug("Keeping {}: it isn't empty", directory)
    }
}
