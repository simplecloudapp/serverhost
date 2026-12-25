package app.simplecloud.serverhost.runtime.process.java

import app.simplecloud.serverhost.runtime.process.Platform
import app.simplecloud.serverhost.runtime.process.runAndReadOutput
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

object JavaVersionDetector {

    private val operatingSystem = Platform.detectCurrent().os
    private val isMac = operatingSystem == "darwin"
    private const val JAVA_EXECUTABLE_NAME = "java"
    private const val MACOS_JAVA_LAUNCHER = "/usr/bin/java"
    private val COMMAND_TIMEOUT = 5.seconds

    // Services often run with a short PATH; these hold the system's default `java`.
    private val unixSystemBinDirectories = listOf(File("/usr/bin"), File("/bin"), File("/usr/local/bin"))

    private val linuxJavaDirectories = listOf(
        File("/usr/lib/jvm"),
        File("/usr/java"),
        File("/opt/java"),
        File("/usr/local/java"),
        File("/opt/openjdk"),
        File("/usr/local/openjdk"),
    )

    fun detectAllJavaVersions(): List<JavaInstallation> {
        // Systems other than macOS (Linux, the BSDs) are searched like Linux.
        val installations = when {
            isMac -> findMacOSInstallations()
            else -> findLinuxInstallations()
        }

        // A command interrupted during discovery skipped its JDK; throwing keeps the incomplete result from being used.
        if (Thread.interrupted()) {
            throw InterruptedException("Java discovery was interrupted")
        }

        return installations.sortedBy { it.version }
    }

    private fun findMacOSInstallations(): List<JavaInstallation> {
        val userHome = System.getProperty("user.home")
        val macOSJavaDirectories = listOf(
            File("/Library/Java/JavaVirtualMachines"),
            File("/System/Library/Java/JavaVirtualMachines"),
            File(userHome, "Library/Java/JavaVirtualMachines"),
            File("/opt/homebrew/opt"),
            File("/usr/local/opt"),
        )
        val crossPlatformExecutables = listCrossPlatformExecutables(unixSystemBinDirectories, macOSJavaDirectories)
        val sdkmanExecutables = listSdkmanExecutables()
        val listedInstallations = listMacOSInstallations()
        return findJavaInstallations(crossPlatformExecutables + sdkmanExecutables, listedInstallations)
    }

    private fun findLinuxInstallations(): List<JavaInstallation> {
        val crossPlatformExecutables = listCrossPlatformExecutables(unixSystemBinDirectories, linuxJavaDirectories)
        val sdkmanExecutables = listSdkmanExecutables()
        val packageExecutables = listLinuxPackageExecutables()
        return findJavaInstallations(crossPlatformExecutables + sdkmanExecutables + packageExecutables)
    }

    /**
     * Resolves each candidate `java` to the real path of its Java home and runs `java -version` once per home, in the
     * order the candidates come in. A home that [listedInstallations] already has (macOS's `java_home -V` prints the
     * versions) is taken from there without running its `java`.
     */
    internal fun findJavaInstallations(
        candidateExecutables: List<File>,
        listedInstallations: List<JavaInstallation> = emptyList(),
    ): List<JavaInstallation> {
        val listedExecutables = listedInstallations.map { File(it.executablePath) }
        val javaHomes = resolveUniqueJavaHomes(candidateExecutables + listedExecutables)
        val listedInstallationsByHome = indexByRealJavaHome(listedInstallations)
        return javaHomes.mapNotNull { javaHome -> findListedOrAnalyzeJavaHome(javaHome, listedInstallationsByHome) }
    }

    // Each home once: several candidates often lead to the same JDK.
    private fun resolveUniqueJavaHomes(candidateExecutables: List<File>): List<String> {
        val javaHomes = candidateExecutables.mapNotNull(::findJavaHomeFromExecutable)
        return javaHomes.distinct()
    }

    private fun indexByRealJavaHome(installations: List<JavaInstallation>): Map<String, JavaInstallation> = buildMap {
        for (installation in installations) {
            val realJavaHome = findJavaHomeFromExecutable(File(installation.executablePath))
            if (realJavaHome != null) {
                put(realJavaHome, installation)
            }
        }
    }

    private fun findListedOrAnalyzeJavaHome(
        javaHome: String,
        listedInstallationsByHome: Map<String, JavaInstallation>,
    ): JavaInstallation? = listedInstallationsByHome[javaHome] ?: analyzeJavaHome(javaHome)

    private fun listCrossPlatformExecutables(
        systemBinDirectories: List<File>,
        javaDirectories: List<File>,
    ): List<File> {
        val pathDirectories = listPathDirectories()
        return buildList {
            addAll(listJavaHomeExecutables())
            addAll(listExecutablesInDirectories(pathDirectories + systemBinDirectories))
            addAll(javaDirectories.flatMap(::listJavaDirectoryExecutables))
            addAll(listJabbaExecutables())
        }
    }

    // JAVA_HOME and the JDK the serverhost itself runs on.
    internal fun listJavaHomeExecutables(
        javaHome: String? = System.getenv("JAVA_HOME"),
        runtimeJavaHome: String? = System.getProperty("java.home"),
    ): List<File> {
        val configuredHomes = listOfNotNull(javaHome, runtimeJavaHome)
        val nonBlankHomes = configuredHomes.filter { it.isNotBlank() }
        val javaHomes = nonBlankHomes.map(::File)
        return javaHomes.map(::javaExecutableOf)
    }

    private fun listPathDirectories(): List<File> {
        val pathEntries = System.getenv("PATH").orEmpty().split(File.pathSeparator)
        val nonEmptyEntries = pathEntries.filter { it.isNotEmpty() }
        return nonEmptyEntries.map(::File)
    }

    internal fun listExecutablesInDirectories(directories: List<File>): List<File> =
        directories.map { directory -> File(directory, JAVA_EXECUTABLE_NAME) }

    // The JDK the directory is or the JDKs in it, also as macOS bundles and Homebrew formulas.
    internal fun listJavaDirectoryExecutables(directory: File): List<File> {
        val children = directory.listFiles().orEmpty().filter { it.isDirectory }
        val possibleRoots = listOf(directory) + children
        val possibleJavaHomes = possibleRoots.flatMap(::listJdkLayouts)
        return possibleJavaHomes.map(::javaExecutableOf)
    }

    private fun listJdkLayouts(root: File): List<File> = listOf(
        root,
        File(root, "Contents/Home"),
        File(root, "libexec/openjdk.jdk/Contents/Home"),
    )

    internal fun listSdkmanExecutables(
        sdkmanDir: String? = System.getenv("SDKMAN_DIR"),
        userHome: String = System.getProperty("user.home"),
    ): List<File> {
        val sdkmanRoot = when {
            sdkmanDir.isNullOrBlank() -> File(userHome, ".sdkman")
            else -> File(sdkmanDir)
        }
        return listJavaDirectoryExecutables(File(sdkmanRoot, "candidates/java"))
    }

    // A link among the JDKs, such as `current`, resolves to one of them and counts once.
    private fun listJabbaExecutables(): List<File> {
        val jabbaHomeEnv = System.getenv("JABBA_HOME")
        val jabbaHome = when {
            jabbaHomeEnv.isNullOrBlank() -> File(System.getProperty("user.home"), ".jabba")
            else -> File(jabbaHomeEnv)
        }
        return listJavaDirectoryExecutables(File(jabbaHome, "jdk"))
    }

    // Not /usr/lib/jvm: findLinuxInstallations scans it as one of the linuxJavaDirectories.
    private fun listLinuxPackageExecutables(): List<File> {
        val userHome = System.getProperty("user.home")
        val snapPackages = listOpenJdkDirectories(File("/snap"))
        val flatpakRuntimes = listOpenJdkDirectories(File("/var/lib/flatpak/runtime"))
        val userDirectories = listOf(
            File(userHome, ".local/share/java"),
            File(userHome, "java"),
            File(userHome, ".java"),
        )
        return buildList {
            addAll(snapPackages.flatMap(::listJavaDirectoryExecutables))
            addAll(flatpakRuntimes.flatMap(::listFlatpakExecutables))
            add(File("/etc/alternatives/java"))
            addAll(userDirectories.flatMap(::listJavaDirectoryExecutables))
        }
    }

    private fun listOpenJdkDirectories(parent: File): List<File> {
        val children = parent.listFiles().orEmpty().filter { it.isDirectory }
        return children.filter { it.name.contains("openjdk", ignoreCase = true) }
    }

    private fun listFlatpakExecutables(runtime: File): List<File> {
        val versionDirectories = runtime.listFiles().orEmpty().filter { it.isDirectory }
        val javaHomes = versionDirectories.map { versionDirectory -> File(versionDirectory, "active/files") }
        return javaHomes.map(::javaExecutableOf)
    }

    private fun listMacOSInstallations(): List<JavaInstallation> {
        val output = executeCommand(listOf("/usr/libexec/java_home", "-V"))
        return parseMacOSJavaHomeOutput(output)
    }

    private fun analyzeJavaHome(javaHome: String): JavaInstallation? {
        val javaExecutable = javaExecutableOf(File(javaHome))
        val versionOutput = executeCommand(listOf(javaExecutable.absolutePath, "-version"))
        val version = parseJavaVersion(versionOutput)
        return when (version) {
            null -> null
            else -> JavaInstallation(version, javaExecutable.absolutePath)
        }
    }

    private fun javaExecutableOf(javaHome: File): File = File(javaHome, "bin/$JAVA_EXECUTABLE_NAME")

    // Follows links such as /usr/bin/java -> /etc/alternatives/java, so each JDK is found once, under its real path.
    // A link to something other than a JDK's java (Gentoo's eselect script, snap) belongs to the directory of the link.
    private fun findJavaHomeFromExecutable(executable: File): String? {
        val realExecutable = canonicalFileOrNull(executable) ?: return null
        val linkDirectory = executable.absoluteFile.parentFile ?: return null
        // Real as well, so /bin and /usr/bin on a merged /usr count once.
        val realLinkDirectory = canonicalFileOrNull(linkDirectory) ?: return null
        // macOS's launcher stub isn't a JDK, and with JAVA_HOME=/usr it runs itself forever.
        // `java_home -V` lists the JDKs it would pick from.
        val isMacLauncherStub = isMac && realExecutable.path == MACOS_JAVA_LAUNCHER
        val isJdkJava = realExecutable.name == JAVA_EXECUTABLE_NAME &&
            realExecutable.parentFile?.name == "bin"
        val binDir = when {
            isJdkJava -> realExecutable.parentFile
            else -> realLinkDirectory
        }

        return when {
            isMacLauncherStub || !realExecutable.isFile || !realExecutable.canExecute() -> null
            binDir.name != "bin" -> null
            else -> binDir.parentFile?.absolutePath
        }
    }

    private fun canonicalFileOrNull(file: File): File? = try {
        file.canonicalFile
    } catch (ignored: IOException) {
        null
    }

    // Runs the command itself, without a shell, so paths need no quoting and no shell is left behind on a timeout. A
    // command that can't be run, doesn't exit in time or is interrupted counts as one without output.
    private fun executeCommand(command: List<String>): String = try {
        val result = runAndReadOutput(command, COMMAND_TIMEOUT)
        result.output.trim()
    } catch (ignored: InterruptedException) {
        // detectAllJavaVersions throws for it, so the incomplete result isn't used.
        Thread.currentThread().interrupt()
        ""
    } catch (ignored: IOException) {
        ""
    }

    private fun parseJavaVersion(output: String): String? {
        val lines = output.split("\n")

        for (line in lines) {
            val versionRegex = """(?:openjdk|java)\s+version\s+"([^"]+)"""".toRegex(RegexOption.IGNORE_CASE)
            val match = versionRegex.find(line)
            if (match != null) {
                return match.groupValues[1]
            }

            val altVersionRegex = """"(\d+[\d\._-]+)"""".toRegex()
            val altMatch = altVersionRegex.find(line)
            if (altMatch != null && line.contains("version", ignoreCase = true)) {
                return altMatch.groupValues[1]
            }
        }

        return null
    }

    // The header and the default home at the end don't have the quoted vendor and name, so they match no line.
    internal fun parseMacOSJavaHomeOutput(output: String): List<JavaInstallation> {
        val lines = output.split("\n")
        val trimmedLines = lines.map { it.trim() }
        return trimmedLines.mapNotNull(::parseMacOSJavaHomeLine)
    }

    // `21.0.2 (arm64) "Eclipse Adoptium" - "OpenJDK 21.0.2" /Library/Java/JavaVirtualMachines/temurin-21.jdk/...`
    private fun parseMacOSJavaHomeLine(line: String): JavaInstallation? {
        val javaHomeRegex = """([^"]*)\s+"[^"]+"\s+-\s+"[^"]+"\s+(.+)""".toRegex()
        val match = javaHomeRegex.find(line) ?: return null

        val versionAndArchitecture = match.groupValues[1].trim()
        val javaHome = File(match.groupValues[2].trim())
        val versionMatch = """(\d+[\d\._-]+)""".toRegex().find(versionAndArchitecture)
        val version = when (versionMatch) {
            null -> versionAndArchitecture
            else -> versionMatch.groupValues[1]
        }

        return when {
            javaHome.exists() -> JavaInstallation(version, javaExecutableOf(javaHome).absolutePath)
            else -> null
        }
    }
}
