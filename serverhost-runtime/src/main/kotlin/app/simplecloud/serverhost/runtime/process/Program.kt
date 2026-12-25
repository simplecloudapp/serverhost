package app.simplecloud.serverhost.runtime.process

/**
 * What a [ProcessHost] should run: a command line and the [runtime] it needs. Every host gets the same program and
 * derives its own ready-to-run form from it.
 *
 * @property command the argv; the first element is an executable relative to the working directory or found on
 * `PATH`. Hosts pass every element to the process unchanged, as one argument each; what the program does with them
 * is its own business (a `/bin/sh -c` program, for example, expands and splits its payload).
 */
data class Program(
    val command: List<String>,
    val runtime: Runtime = Runtime.None,
) {

    init {
        require(command.isNotEmpty()) { "A program needs a command" }
    }
}
