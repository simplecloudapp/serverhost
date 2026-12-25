package app.simplecloud.serverhost.runtime.process.docker

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines

/**
 * Stands in for the `docker` executable: a shell script in [directory] that records every call's arguments and
 * answers each subcommand (`run`, `inspect`, `image`, ...) as [answers] say; others succeed without output. `run`
 * writes [CONTAINER_ID] into its `--cidfile` when [runCreatesContainer] is set, and then runs the shell commands
 * [afterRun] with the cidfile's path in `${'$'}cidfile`.
 */
internal class FakeDocker(
    private val directory: Path,
    private val answers: Map<String, Answer>,
    private val runCreatesContainer: Boolean = true,
    private val afterRun: String = "",
) {

    private val callLog = directory.resolve("docker-calls.log")

    val executable: Path = writeScript()

    fun createCli() = DockerCli(executable.toString())

    /**
     * The arguments of every call so far, one string per call.
     */
    fun calls(): List<String> = when {
        callLog.exists() -> callLog.readLines()
        else -> emptyList()
    }

    private fun writeScript(): Path {
        val cidFileWriter = when {
            runCreatesContainer -> CID_FILE_WRITER
            else -> ""
        }
        val afterRunCommands = when {
            afterRun.isEmpty() -> ""
            else -> "if [ \"${'$'}1\" = run ]; then $afterRun; fi"
        }
        val answerCases = answers.entries.joinToString("\n") { (subcommand, answer) ->
            "  $subcommand) printf '%s\\n' ${quoteForShell(answer.output)}; exit ${answer.exitCode} ;;"
        }
        val script = """
            |#!/bin/sh
            |printf '%s\n' "${'$'}*" >> '$callLog'
            |$cidFileWriter
            |$afterRunCommands
            |case "${'$'}1" in
            |$answerCases
            |  *) exit 0 ;;
            |esac
        """.trimMargin()
        val file = directory.resolve("docker")
        Files.writeString(file, script)
        file.toFile().setExecutable(true)
        return file
    }

    // Single quotes, with each single quote in [text] closed, escaped and reopened.
    private fun quoteForShell(text: String): String {
        val escaped = text.replace("'", "'\\''")
        return "'$escaped'"
    }

    data class Answer(val exitCode: Int, val output: String = "")

    companion object {
        const val CONTAINER_ID = "container-abc"

        private val CID_FILE_WRITER = """
            |if [ "${'$'}1" = run ]; then
            |  previous=""
            |  for argument in "${'$'}@"; do
            |    if [ "${'$'}previous" = "--cidfile" ]; then cidfile="${'$'}argument"; fi
            |    previous="${'$'}argument"
            |  done
            |  printf '%s\n' '$CONTAINER_ID' > "${'$'}cidfile"
            |fi
        """.trimMargin()
    }
}
