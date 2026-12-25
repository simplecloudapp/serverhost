package app.simplecloud.serverhost.runtime.update

import org.apache.logging.log4j.LogManager
import java.io.File

/**
 * Replaces the executable of a configured `sc` or `simplecloud` command with the quoted path where it is found, so the
 * shell or session that runs the command doesn't depend on its own PATH. Other commands run as they are configured.
 */
internal object RestartCommandResolver {

    private val logger = LogManager.getLogger(RestartCommandResolver::class.java)
    private val CLI_EXECUTABLES = setOf("sc", "simplecloud")
    private val WHITESPACE = Regex("\\s+")

    /**
     * [command] with its `sc` or `simplecloud` executable, exactly the one it names, replaced by the path where it is
     * found on the `PATH` of [environment], quoted for `sh`; any other command unchanged. Throws if `sc` or
     * `simplecloud` is not on the `PATH`.
     */
    fun resolveCommand(command: String, environment: Map<String, String>): String {
        val parts = command.split(WHITESPACE, limit = 2)
        val executable = parts[0]
        val arguments = parts.getOrElse(1) { "" }
        return when (executable) {
            in CLI_EXECUTABLES -> resolveCliCommand(command, executable, arguments, environment)
            else -> command
        }
    }

    private fun resolveCliCommand(
        command: String,
        executable: String,
        arguments: String,
        environment: Map<String, String>,
    ): String {
        val executablePath = findExecutable(executable, environment)
        checkNotNull(executablePath) { "Could not find '$executable' of the command '$command' on the PATH" }
        logger.info("Found '{}' at '{}'", executable, executablePath)

        val quotedExecutable = quoteExecutable(executablePath)
        return when {
            arguments.isEmpty() -> quotedExecutable
            else -> "$quotedExecutable $arguments"
        }
    }

    private fun findExecutable(executable: String, environment: Map<String, String>): String? {
        val directories = splitPathList(environment["PATH"])
        val candidates = directories.map { directory -> File(directory, executable) }
        val executableFile = candidates.firstOrNull(::isExecutableFile)
        return executableFile?.path
    }

    private fun isExecutableFile(file: File): Boolean = file.isFile && file.canExecute()

    private fun quoteExecutable(executablePath: String): String = "'${executablePath.replace("'", "'\"'\"'")}'"
}
