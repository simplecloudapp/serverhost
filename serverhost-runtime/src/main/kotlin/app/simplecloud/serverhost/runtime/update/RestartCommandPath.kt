package app.simplecloud.serverhost.runtime.update

import java.io.File

// The directories the CLI is commonly installed to, besides `~/.bun/bin`.
private val COMMON_BIN_DIRECTORIES = listOf(
    "/usr/local/bin",
    "/opt/homebrew/bin",
    "/usr/bin",
    "/bin",
    "/usr/sbin",
    "/sbin",
    "/snap/bin",
)

/**
 * The PATH an update or restart command runs with, and in which its executable is looked up: the PATH of [environment]
 * followed by `~/.bun/bin` and the directories the CLI is commonly installed to, so the CLI is found there even when
 * the serverhost's own PATH lacks them.
 */
internal fun pathWithCommonDirectories(environment: Map<String, String>): String {
    val userHome = findUserHome(environment)
    val additionalPaths = buildList {
        if (userHome != null) add("$userHome/.bun/bin")
        addAll(COMMON_BIN_DIRECTORIES)
    }
    val existingPath = environment["PATH"]
    return mergePathEntries(existingPath, additionalPaths)
}

/** The entries of [existingPath], then [additionalPaths], each only once. */
internal fun mergePathEntries(existingPath: String?, additionalPaths: List<String>): String {
    val existingEntries = splitPathList(existingPath)
    val entries = existingEntries + additionalPaths
    val distinctEntries = entries.distinct()
    return distinctEntries.joinToString(File.pathSeparator)
}

// HOME, else the home directory Java reports.
private fun findUserHome(environment: Map<String, String>): String? {
    val home = environment["HOME"]
    val javaUserHome: String? = System.getProperty("user.home")
    return when {
        !home.isNullOrBlank() -> home
        !javaUserHome.isNullOrBlank() -> javaUserHome
        else -> null
    }
}
