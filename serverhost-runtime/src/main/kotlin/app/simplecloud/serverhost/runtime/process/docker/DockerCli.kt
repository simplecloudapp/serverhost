package app.simplecloud.serverhost.runtime.process.docker

import app.simplecloud.serverhost.runtime.process.CommandResult
import app.simplecloud.serverhost.runtime.process.runAndReadOutput
import org.apache.logging.log4j.LogManager
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The `docker` commands the Docker host needs. A command that can't run counts as failed.
 *
 * @param docker the `docker` executable; tests pass a script that stands in for it
 */
internal class DockerCli(private val docker: String = "docker") {

    fun isImagePresent(image: String): Boolean = try {
        val result = runAndReadOutput(listOf(docker, "image", "inspect", image), QUERY_TIMEOUT)
        result.exitCode == 0
    } catch (ignored: IOException) {
        false
    }

    /**
     * Asks `docker info` whether the Docker daemon runs rootless.
     */
    fun checkRootless(): RootlessCheck {
        val result = try {
            runAndReadOutput(listOf(docker, "info", "--format", "{{.SecurityOptions}}"), QUERY_TIMEOUT)
        } catch (exception: IOException) {
            return RootlessCheck.Failed(exception.toString())
        }
        return parseRootlessCheck(result)
    }

    // A pull can take minutes, so it has no timeout. Its progress is discarded, so it can't fill the pipe.
    fun pull(image: String): Boolean {
        val exitCode = try {
            ProcessBuilder(docker, "pull", image)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
                .waitFor()
        } catch (exception: IOException) {
            logger.error("Error pulling Docker image $image", exception)
            return false
        }
        return when (exitCode) {
            0 -> {
                logger.info("Successfully pulled Docker image $image")
                true
            }

            else -> {
                logger.error("Failed to pull Docker image $image (exit code $exitCode)")
                false
            }
        }
    }

    /**
     * Runs `docker` with the [runArguments] of a detached `docker run` (see [DockerRunCommand]) and returns whether it
     * succeeded. The container's ID is in the arguments' cidfile, which Docker also writes when it created a container
     * that then failed to start.
     */
    fun runContainer(runArguments: List<String>): Boolean {
        val result = try {
            runToEnd(listOf(docker) + runArguments)
        } catch (exception: IOException) {
            logger.error("Failed to run docker", exception)
            return false
        }
        return when (result.exitCode) {
            0 -> true

            else -> {
                logger.error("Failed to start Docker container (exit code ${result.exitCode}): ${result.output}")
                false
            }
        }
    }

    fun readState(containerId: String): ContainerState = try {
        val inspectCommand = listOf(docker, "inspect", "-f", "{{.State.Running}}", containerId)
        val result = runAndReadOutput(inspectCommand, QUERY_TIMEOUT)
        parseState(result)
    } catch (exception: IOException) {
        logger.warn("Failed to ask Docker whether container $containerId runs", exception)
        ContainerState.UNKNOWN
    }

    /**
     * Blocks until the container exits and returns its exit code, or `null` if `docker wait` failed.
     */
    fun waitForExit(containerId: String): Int? = try {
        val result = runToEnd(listOf(docker, "wait", containerId))
        val exitCode = result.output.trim().toIntOrNull()
        if (exitCode == null) {
            logger.error("docker wait failed for container $containerId: ${result.output}")
        }
        exitCode
    } catch (exception: IOException) {
        logger.error("Error waiting for container $containerId", exception)
        null
    }

    fun stop(containerId: String) {
        val stopped = runAndLogFailure(listOf(docker, "stop", "-t", STOP_TIMEOUT_SECONDS, containerId), STOP_TIMEOUT)
        if (stopped) {
            logger.info("Stopped container $containerId")
        }
    }

    // `docker stop` on a container that isn't running succeeds without doing anything, so it is removed either way.
    fun stopAndRemove(containerId: String) {
        logger.info("Stopping and removing Docker container $containerId")
        stop(containerId)
        val removed = runAndLogFailure(listOf(docker, "rm", containerId), QUERY_TIMEOUT)
        if (removed) {
            logger.info("Docker container $containerId removed")
        }
    }

    // Whether the command succeeded; its failure is logged.
    private fun runAndLogFailure(command: List<String>, timeout: Duration): Boolean {
        val result = try {
            runAndReadOutput(command, timeout)
        } catch (exception: IOException) {
            logger.warn("Failed to run docker ${command[1]}", exception)
            return false
        }
        return when (result.exitCode) {
            0 -> true

            else -> {
                logger.warn("docker ${command[1]} failed (exit code ${result.exitCode}): ${result.output.trim()}")
                false
            }
        }
    }

    // For commands that take as long as they take: `docker run` and `docker wait`. The output is read until the
    // command exits.
    private fun runToEnd(command: List<String>): CommandResult {
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { reader -> reader.readText() }
        val exitCode = process.waitFor()
        return CommandResult(exitCode, output)
    }

    companion object {
        private const val STOP_TIMEOUT_SECONDS = "30"

        // Long enough for `docker stop` to wait its STOP_TIMEOUT_SECONDS and then kill the container.
        private val STOP_TIMEOUT = 60.seconds
        private val QUERY_TIMEOUT = 30.seconds
        private val logger = LogManager.getLogger(DockerCli::class.java)

        // `docker info` lists this security option for a rootless daemon.
        private const val ROOTLESS_SECURITY_OPTION = "name=rootless"

        // The Go template error of a `docker info` without that field, such as Podman's: "can't evaluate field
        // SecurityOptions in type *define.Info".
        private const val MISSING_SECURITY_OPTIONS_ERROR = "can't evaluate field SecurityOptions"

        // `docker inspect` reports a container that doesn't exist with an error containing "No such".
        private const val MISSING_CONTAINER_ERROR = "No such"

        internal fun parseRootlessCheck(result: CommandResult): RootlessCheck {
            val answer = result.output.trim()
            val succeeded = result.exitCode == 0
            return when {
                succeeded && answer.contains(ROOTLESS_SECURITY_OPTION) -> RootlessCheck.Rootless
                succeeded -> RootlessCheck.NotRootless
                answer.contains(MISSING_SECURITY_OPTIONS_ERROR) -> RootlessCheck.NoSecurityOptions
                else -> RootlessCheck.Failed("exit code ${result.exitCode}: $answer")
            }
        }

        internal fun parseState(result: CommandResult): ContainerState {
            val answer = result.output.trim()
            val succeeded = result.exitCode == 0
            return when {
                succeeded && answer == "true" -> ContainerState.RUNNING
                succeeded && answer == "false" -> ContainerState.NOT_RUNNING
                !succeeded && answer.contains(MISSING_CONTAINER_ERROR, ignoreCase = true) -> ContainerState.NOT_RUNNING
                else -> ContainerState.UNKNOWN
            }
        }
    }
}
