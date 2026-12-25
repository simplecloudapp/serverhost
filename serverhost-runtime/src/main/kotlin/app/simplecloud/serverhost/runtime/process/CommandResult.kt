package app.simplecloud.serverhost.runtime.process

import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration

/**
 * What a short command run by [runAndReadOutput] printed, with its exit code, so callers can tell failures apart from
 * output.
 *
 * @property output the output, with the error output merged into it
 */
data class CommandResult(
    val exitCode: Int,
    val output: String,
)

/**
 * Runs [command] on this machine without a shell and waits up to [timeout] for it. The output is read on another
 * thread while the command runs: read before waiting, a command that hangs would block the caller past [timeout], and
 * read after, a full pipe would block the command.
 *
 * Throws an [IOException] if the command can't be started, its output can't be read, or it hasn't exited within
 * [timeout]; in that last case it is killed, together with the processes it started, and so it is when the waiting
 * thread is interrupted, which throws the [InterruptedException].
 */
fun runAndReadOutput(command: List<String>, timeout: Duration): CommandResult {
    val process = ProcessBuilder(command)
        .redirectErrorStream(true)
        .start()
    val output = FutureTask { process.inputStream.bufferedReader().use { reader -> reader.readText() } }
    Thread.ofVirtual().start(output)
    val exited = try {
        process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    } catch (exception: InterruptedException) {
        killWithDescendants(process)
        throw exception
    }
    if (!exited) {
        killWithDescendants(process)
        throw IOException("${command.first()} did not exit within $timeout")
    }
    // A process the command started can keep the output open after the command exited, so this waits too.
    val text = readOutput(output, command, timeout)
    return CommandResult(process.exitValue(), text)
}

private fun readOutput(output: FutureTask<String>, command: List<String>, timeout: Duration): String = try {
    output.get(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
} catch (exception: ExecutionException) {
    throw IOException("Failed to read the output of ${command.first()}", exception)
} catch (exception: TimeoutException) {
    throw IOException("The output of ${command.first()} did not end within $timeout", exception)
}

// A command that is a script may have started the real program, which would keep running and keep the output open.
private fun killWithDescendants(process: Process) {
    val descendants = process.descendants().toList()
    for (descendant in descendants) {
        descendant.destroyForcibly()
    }
    process.destroyForcibly()
}
