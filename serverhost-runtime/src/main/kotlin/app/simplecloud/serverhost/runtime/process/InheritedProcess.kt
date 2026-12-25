package app.simplecloud.serverhost.runtime.process

import org.apache.logging.log4j.LogManager
import java.io.File
import java.io.IOException

private val logger = LogManager.getLogger("app.simplecloud.serverhost.runtime.process.InheritedProcess")

/**
 * The environment a process started from this one inherits.
 */
fun inheritedEnvironment(): Map<String, String> = ProcessBuilder().environment().toMap()

/**
 * Starts [command] in [workingDirectory] with the inherited environment plus [extraEnvironment]. The process writes to
 * this process's stdout and stderr and gets no input.
 */
fun startWithInheritedOutput(
    command: List<String>,
    workingDirectory: File,
    extraEnvironment: Map<String, String>,
): Process {
    val processBuilder = ProcessBuilder(command)
        .directory(workingDirectory)
        .redirectOutput(ProcessBuilder.Redirect.INHERIT)
        .redirectError(ProcessBuilder.Redirect.INHERIT)
    processBuilder.environment().putAll(extraEnvironment)

    val process = processBuilder.start()
    closeInput(process)
    return process
}

// Closing the input tells the process that no input follows. If that fails, it still gets none, but one that reads its
// input waits for more.
private fun closeInput(process: Process) {
    try {
        process.outputStream.close()
    } catch (exception: IOException) {
        logger.warn("Failed to close the input of process {}", process.pid(), exception)
    }
}
