package app.simplecloud.serverhost.runtime.process.java

/**
 * A JDK found on this machine, so a server that needs its Java version can be started with its [executablePath].
 *
 * @param version the version `java -version` or macOS's `java_home -V` printed, e.g. `21.0.8` or `1.8.0_462`
 */
data class JavaInstallation(
    val version: String,
    val executablePath: String,
)
