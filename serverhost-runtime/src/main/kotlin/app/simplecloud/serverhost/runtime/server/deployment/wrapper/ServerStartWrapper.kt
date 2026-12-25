package app.simplecloud.serverhost.runtime.server.deployment.wrapper

import app.simplecloud.serverhost.runtime.process.Platform
import app.simplecloud.serverhost.runtime.process.Program
import app.simplecloud.serverhost.runtime.process.runAndReadOutput
import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.deployment.ServerFiles
import app.simplecloud.serverhost.runtime.server.deployment.StartServerInformation
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * SimpleCloud's start wrapper for servers: a Go binary that runs the server command, pings the server and reports it
 * to the network. Every server runs under it: [extractAndCopyInto] puts the binary into the server directory, and
 * [wrap] turns the server program into the program the host starts.
 *
 * The wrapper is started through `/bin/sh -c`, so `$VARIABLES` in blueprint arguments keep expanding on every host;
 * `exec` replaces the shell, so the wrapper is the process the host tracks and stops (the program of the screen window
 * or tmux pane, the container's main process). The wrapper splits its `--command` at whitespace and runs it in its
 * working directory, the server directory. It reads the network secret from `SIMPLECLOUD_NETWORK_SECRET` in its
 * environment (see [ServerLaunchSpecBuilder]), so the secret isn't on its command line, where every local user could
 * read it.
 */
class ServerStartWrapper(
    private val cachePath: Path,
    private val networkId: String,
    private val natsUrl: String,
    private val serverHostId: String,
    private val serverHostIp: String,
) {

    // The copy in the server directory is checked on this machine, whatever platform the host runs it on.
    private val thisMachine = Platform.detectCurrent()

    private val extractor = StartWrapperExtractor()

    /**
     * Extracts the wrapper binary for [platform] into the cache if it isn't there yet, copies it into
     * [serverDirectory] as [FILE_NAME] and checks that it can run (on macOS after removing its quarantine attribute).
     */
    fun extractAndCopyInto(serverDirectory: Path, platform: Platform) {
        val cachedWrapper = extractIntoCache(platform)
        val wrapper = serverDirectory.resolve(FILE_NAME)
        ServerFiles.copyExecutable(cachedWrapper, wrapper)
        removeQuarantineAttribute(wrapper)
        val problem = findVerificationProblem(wrapper)
        check(problem == null) { "Start wrapper verification failed: $problem\nWrapper path: $wrapper" }
    }

    /**
     * Wraps [server] in the program that runs it under the wrapper placed by [extractAndCopyInto], with the runtime
     * [server] needs. The server's arguments are joined with spaces into `--command`, which the wrapper splits at
     * whitespace again, so an argument containing whitespace becomes several arguments.
     */
    fun wrap(server: Program, information: StartServerInformation): Program {
        val serverCommand = server.command.joinToString(" ")
        val flags = buildFlags(information)
        val wrapperCommandLine = buildCommandLine(serverCommand, flags)
        val shellCommand = listOf("/bin/sh", "-c", "exec $wrapperCommandLine")
        return Program(shellCommand, server.runtime)
    }

    // The wrapper's flags besides --command.
    internal fun buildFlags(information: StartServerInformation): List<Pair<String, String>> {
        val request = information.startServerRequest
        return listOf(
            "--network-id" to networkId,
            "--nats-url" to natsUrl,
            "--server-host-id" to serverHostId,
            "--server-id" to request.serverId,
            "--server-address" to "$serverHostIp:${information.port}",
            "--max-memory" to request.baseConfig().maxMemory.toString(),
        )
    }

    /**
     * Builds `./start-wrapper --command "<server command>" <flag> "<value>" …`.
     */
    internal fun buildCommandLine(serverCommand: String, flags: List<Pair<String, String>>): String {
        val allFlags = listOf("--command" to serverCommand) + flags
        val quotedFlags = allFlags.map { (flag, value) -> "$flag ${quoteForShell(value)}" }
        val arguments = quotedFlags.joinToString(" ")
        return "./$FILE_NAME $arguments"
    }

    // Double quotes with `\` and `"` escaped, so the shell passes the value on as one argument. It still expands
    // `$VARIABLES`, `$(…)` and backticks in it: blueprint arguments rely on `$VARIABLES`, and the serverhost's own
    // values are IDs, URLs and numbers, in which these characters don't occur in practice.
    private fun quoteForShell(value: String): String {
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }

    private fun extractIntoCache(platform: Platform): Path = try {
        extractor.extractWrapper(cachePath, platform)
    } catch (e: IOException) {
        throw IllegalStateException(describeExtractionFailure(e), e)
    }

    // Returns what keeps the wrapper from running, or `null` if nothing does.
    private fun findVerificationProblem(wrapperPath: Path): String? {
        if (!Files.exists(wrapperPath)) {
            return "Wrapper binary does not exist at $wrapperPath"
        }

        if (!Files.isExecutable(wrapperPath)) {
            return "Wrapper binary is not executable at $wrapperPath"
        }

        val fileSize = Files.size(wrapperPath)
        if (fileSize < MIN_BINARY_SIZE_BYTES) {
            return "Wrapper binary appears corrupted (size: $fileSize bytes, expected >= $MIN_BINARY_SIZE_BYTES)"
        }

        return null
    }

    // macOS may refuse to run a copied binary that carries a quarantine attribute. Both commands fail harmlessly when
    // there is no such attribute.
    private fun removeQuarantineAttribute(path: Path) {
        if (thisMachine.os != "darwin") return
        val commands = listOf(
            listOf("xattr", "-d", "com.apple.quarantine", path.toString()),
            listOf("xattr", "-rc", path.toString()),
        )
        for (command in commands) {
            try {
                runAndReadOutput(command, XATTR_TIMEOUT)
            } catch (ignored: IOException) {
                // An attribute that stays may keep the wrapper from running; the server's start fails then.
            }
        }
    }

    private fun describeExtractionFailure(e: IOException): String {
        val explanation = """
            Failed to extract the start wrapper: ${e.message}
            A release serverhost contains the start wrapper of every supported platform, so if there is none for this
            platform, it isn't supported. A serverhost built from source also needs Go at build time: install it from
            https://go.dev/dl/ and rebuild.
        """.trimIndent()
        return listOf(explanation, StartWrapperExtractor.SUPPORTED_PLATFORMS).joinToString("\n\n")
    }

    companion object {
        /**
         * The name of the wrapper in the server directory.
         */
        const val FILE_NAME = "start-wrapper"
        private const val MIN_BINARY_SIZE_BYTES = 1000L
        private val XATTR_TIMEOUT = 10.seconds
    }
}
