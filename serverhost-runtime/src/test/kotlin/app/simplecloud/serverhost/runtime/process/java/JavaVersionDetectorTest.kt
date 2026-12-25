package app.simplecloud.serverhost.runtime.process.java

import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class JavaVersionDetectorTest {

    @TempDir
    lateinit var temporaryDirectory: Path

    @Test
    fun `parses existing installations from java_home output`() {
        val jdk17 = Files.createTempDirectory(temporaryDirectory, "jdk-17")
        val jdk21 = Files.createTempDirectory(temporaryDirectory, "jdk-21")
        val output = """
            Matching Java Virtual Machines (3):
                21.0.2 (arm64) "Eclipse Adoptium" - "OpenJDK 21.0.2" $jdk21
                17.0.9 (x86_64) "Oracle Corporation" - "Java SE 17.0.9" $jdk17
                11.0.1 (x86_64) "Oracle Corporation" - "Java SE 11.0.1" /does/not/exist

            $jdk21
        """.trimIndent()

        val installations = JavaVersionDetector.parseMacOSJavaHomeOutput(output)

        val executable = "bin${File.separator}java"
        assertEquals(
            listOf(
                JavaInstallation("21.0.2", File(jdk21.toFile(), executable).absolutePath),
                JavaInstallation("17.0.9", File(jdk17.toFile(), executable).absolutePath),
            ),
            installations,
        )
        jdk17.toFile().delete()
        jdk21.toFile().delete()
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `the running JDK is found when JAVA_HOME is missing or invalid`() {
        val runtimeHome = createJavaHome("custom-runtime")

        for (javaHome in listOf(null, "", temporaryDirectory.resolve("missing").toString())) {
            val candidates = JavaVersionDetector.listJavaHomeExecutables(javaHome, runtimeHome.toString())
            val installation = JavaVersionDetector.findJavaInstallations(candidates).single()
            assertEquals(javaIn(runtimeHome), installation.executablePath)
        }
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `JAVA_HOME comes first and a link to the running JDK is found once`() {
        val configuredHome = createJavaHome("configured-java")
        val runtimeHome = createJavaHome("custom-runtime")

        val bothCandidates = JavaVersionDetector.listJavaHomeExecutables(
            configuredHome.toString(),
            runtimeHome.toString(),
        )
        val bothInstallations = JavaVersionDetector.findJavaInstallations(bothCandidates)
        assertEquals(listOf(javaIn(configuredHome), javaIn(runtimeHome)), bothInstallations.map { it.executablePath })

        val link = temporaryDirectory.resolve("configured-java-link")
        Files.createSymbolicLink(link, configuredHome)
        val linkCandidates = JavaVersionDetector.listJavaHomeExecutables(link.toString(), configuredHome.toString())
        val linkInstallation = JavaVersionDetector.findJavaInstallations(linkCandidates).single()
        assertEquals(javaIn(configuredHome), linkInstallation.executablePath)
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `executable directories follow alternatives links and find each JDK once`() {
        val javaHome = createJavaHome("jdks/java-21")
        val alternatives = temporaryDirectory.resolve("etc/alternatives/java")
        Files.createDirectories(alternatives.parent)
        Files.createSymbolicLink(alternatives, javaHome.resolve("bin/java"))
        val systemBin = temporaryDirectory.resolve("usr/bin")
        Files.createDirectories(systemBin)
        Files.createSymbolicLink(systemBin.resolve("java"), alternatives)

        val installation = findInDirectories(systemBin, javaHome.resolve("bin")).single()

        assertEquals(javaHome.resolve("bin/java").toString(), installation.executablePath)
        assertEquals("21.0.2", installation.version)
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `java directories find a JDK root and the JDKs in it`() {
        val directHome = createJavaHome("opt/openjdk")
        val versionHome = createJavaHome("usr/lib/jvm/java-21")

        assertEquals(javaIn(directHome), findInJavaDirectory(directHome).single().executablePath)
        assertEquals(javaIn(versionHome), findInJavaDirectory(versionHome.parent).single().executablePath)
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `java directories find macOS bundles and Homebrew formulas`() {
        val bundleHome = createJavaHome("Library/Java/JavaVirtualMachines/temurin.jdk/Contents/Home")
        val brewHome = createJavaHome("usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home")
        val brewBin = temporaryDirectory.resolve("usr/local/opt/openjdk@21/bin")
        Files.createDirectories(brewBin)
        Files.createSymbolicLink(brewBin.resolve("java"), brewHome.resolve("bin/java"))

        val bundles = temporaryDirectory.resolve("Library/Java/JavaVirtualMachines")
        val formulas = temporaryDirectory.resolve("usr/local/opt")
        assertEquals(javaIn(bundleHome), findInJavaDirectory(bundles).single().executablePath)
        assertEquals(javaIn(brewHome), findInJavaDirectory(formulas).single().executablePath)
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `SDKMAN is found in SDKMAN_DIR and its current link counts once`() {
        val javaHome = createJavaHome("custom-sdkman/candidates/java/21-tem")
        Files.createSymbolicLink(javaHome.parent.resolve("current"), javaHome)

        val candidates = JavaVersionDetector.listSdkmanExecutables(
            temporaryDirectory.resolve("custom-sdkman").toString(),
            temporaryDirectory.resolve("unused-home").toString(),
        )
        val installations = JavaVersionDetector.findJavaInstallations(candidates)

        assertEquals(javaIn(javaHome), installations.single().executablePath)
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `SDKMAN falls back to the user home when SDKMAN_DIR is blank`() {
        val javaHome = createJavaHome("user/.sdkman/candidates/java/21-tem")

        val candidates = JavaVersionDetector.listSdkmanExecutables("", temporaryDirectory.resolve("user").toString())
        val installation = JavaVersionDetector.findJavaInstallations(candidates).single()

        assertEquals(javaIn(javaHome), installation.executablePath)
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `broken links and non executable java files are skipped`() {
        val binDirectory = temporaryDirectory.resolve("broken/bin")
        Files.createDirectories(binDirectory)
        Files.createSymbolicLink(binDirectory.resolve("java"), temporaryDirectory.resolve("missing/bin/java"))
        assertTrue(findInDirectories(binDirectory).isEmpty())

        val javaHome = createJavaHome("disabled")
        assertTrue(javaHome.resolve("bin/java").toFile().setExecutable(false, false))
        assertTrue(findInJavaDirectory(javaHome).isEmpty())
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `a link to a launcher script outside any JDK belongs to the directory of the link`() {
        val launcher = temporaryDirectory.resolve("usr/libexec/eselect-java/run-java-tool")
        Files.createDirectories(launcher.parent)
        writeFakeJava(launcher, "echo 'openjdk version \"21.0.2\"' >&2")
        val systemBin = temporaryDirectory.resolve("usr/bin")
        Files.createDirectories(systemBin)
        Files.createSymbolicLink(systemBin.resolve("java"), launcher)

        val installation = findInDirectories(systemBin).single()

        assertEquals(javaIn(temporaryDirectory.resolve("usr")), installation.executablePath)
        assertEquals(systemBin.resolve("java").toString(), installation.executablePath)
        assertEquals("21.0.2", installation.version)
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `a java that hangs is skipped after the timeout and killed with what it started`() {
        val hangingHome = temporaryDirectory.resolve("hanging")
        // Not exec'd: the script starts sleep as a child, as a launcher script would start the JDK.
        writeFakeJava(hangingHome.resolve("bin/java"), "sleep 61.5; true")

        val started = System.nanoTime()
        val installations = findInJavaDirectory(hangingHome)
        val tookSeconds = (System.nanoTime() - started) / 1_000_000_000

        assertTrue(installations.isEmpty())
        assertTrue(tookSeconds < 30, "discovery took $tookSeconds s")
        assertNoProcessLeft("sleep 61.5")
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `an interrupt while waiting for java kills it and keeps the interrupt`() {
        val hangingHome = temporaryDirectory.resolve("hanging")
        writeFakeJava(hangingHome.resolve("bin/java"), "exec sleep 62.5")
        val stillInterrupted = AtomicReference<Boolean>()
        val discovery = Thread {
            findInJavaDirectory(hangingHome)
            stillInterrupted.set(Thread.currentThread().isInterrupted)
        }

        discovery.start()
        Thread.sleep(500)
        discovery.interrupt()
        discovery.join(3_000)

        assertTrue(!discovery.isAlive, "discovery kept waiting after the interrupt")
        assertEquals(true, stillInterrupted.get())
        assertNoProcessLeft("sleep 62.5")
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `a java link to a differently named program belongs to the directory of the link`() {
        val snap = temporaryDirectory.resolve("usr/bin/snap")
        writeFakeJava(snap, "echo 'openjdk version \"21.0.2\"' >&2")
        val snapBin = temporaryDirectory.resolve("snap/bin")
        Files.createDirectories(snapBin)
        Files.createSymbolicLink(snapBin.resolve("java"), snap)

        val installation = findInDirectories(snapBin).single()

        assertEquals(javaIn(temporaryDirectory.resolve("snap")), installation.executablePath)
        assertEquals(snapBin.resolve("java").toString(), installation.executablePath)
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `a launcher link in bin and usr bin of a merged usr is found once`() {
        val launcher = temporaryDirectory.resolve("usr/libexec/eselect-java/run-java-tool")
        Files.createDirectories(launcher.parent)
        writeFakeJava(launcher, "echo 'openjdk version \"21.0.2\"' >&2")
        val usrBin = temporaryDirectory.resolve("usr/bin")
        Files.createDirectories(usrBin)
        Files.createSymbolicLink(usrBin.resolve("java"), launcher)
        val bin = temporaryDirectory.resolve("bin")
        Files.createSymbolicLink(bin, usrBin)

        val installations = findInDirectories(bin, usrBin)

        assertEquals(listOf(javaIn(temporaryDirectory.resolve("usr"))), installations.map { it.executablePath })
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `a java printing more than a pipe holds is still read`() {
        val javaHome = temporaryDirectory.resolve("verbose")
        writeFakeJava(
            javaHome.resolve("bin/java"),
            "head -c 200000 /dev/zero | tr '\\0' 'x'; echo; echo 'openjdk version \"21.0.2\"' >&2",
        )

        assertEquals("21.0.2", findInJavaDirectory(javaHome).single().version)
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `a JDK path with shell characters is run as it is`() {
        val javaHome = createJavaHome("jdk \"quoted\" \$(touch injected) `touch injected`")

        assertEquals(javaIn(javaHome), findInJavaDirectory(javaHome).single().executablePath)
        assertTrue(Files.notExists(temporaryDirectory.resolve("injected")))
        assertTrue(Files.notExists(Path.of("injected")))
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `a JDK found through JAVA_HOME and a directory scan runs java once`() {
        val runLog = temporaryDirectory.resolve("java-runs")
        val javaHome = createCountingJavaHome("usr/lib/jvm/java-21", runLog)
        val javaHomeLink = temporaryDirectory.resolve("java-21-link")
        Files.createSymbolicLink(javaHomeLink, javaHome)
        val javaHomeCandidates = JavaVersionDetector.listJavaHomeExecutables(javaHomeLink.toString(), null)
        val directoryCandidates = JavaVersionDetector.listJavaDirectoryExecutables(javaHome.parent.toFile())

        val installations = JavaVersionDetector.findJavaInstallations(javaHomeCandidates + directoryCandidates)

        assertEquals(1, Files.readAllLines(runLog).size, "times java ran")
        assertEquals(listOf(javaIn(javaHome)), installations.map { it.executablePath })
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `a JDK java_home lists is taken from its list once, without running java`() {
        val runLog = temporaryDirectory.resolve("java-runs")
        val javaHome = createCountingJavaHome("Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home", runLog)
        val javaHomeOutput = """    21.0.8 (arm64) "Eclipse Adoptium" - "OpenJDK 21.0.8" $javaHome"""
        val listedInstallations = JavaVersionDetector.parseMacOSJavaHomeOutput(javaHomeOutput)
        val bundles = temporaryDirectory.resolve("Library/Java/JavaVirtualMachines")
        val directoryCandidates = JavaVersionDetector.listJavaDirectoryExecutables(bundles.toFile())

        val installations = JavaVersionDetector.findJavaInstallations(directoryCandidates, listedInstallations)

        assertEquals(listedInstallations, installations)
        assertTrue(Files.notExists(runLog), "java ran for a JDK java_home already listed")
    }

    @Test
    fun `an interrupted discovery throws instead of returning an incomplete result`() {
        Thread.currentThread().interrupt()
        try {
            assertFailsWith<InterruptedException> { JavaVersionDetector.detectAllJavaVersions() }
        } finally {
            Thread.interrupted()
        }
    }

    private fun assertNoProcessLeft(commandLine: String) {
        val deadline = System.currentTimeMillis() + 5_000
        val isLeft = {
            ProcessHandle.allProcesses().anyMatch { process ->
                process.info().commandLine().orElse("").endsWith(commandLine)
            }
        }
        while (isLeft() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
        }
        assertTrue(!isLeft(), "'$commandLine' is still running")
    }

    private fun findInDirectories(vararg directories: Path): List<JavaInstallation> {
        val directoryFiles = directories.map { it.toFile() }
        val candidates = JavaVersionDetector.listExecutablesInDirectories(directoryFiles)
        return JavaVersionDetector.findJavaInstallations(candidates)
    }

    private fun findInJavaDirectory(directory: Path): List<JavaInstallation> {
        val candidates = JavaVersionDetector.listJavaDirectoryExecutables(directory.toFile())
        return JavaVersionDetector.findJavaInstallations(candidates)
    }

    // A fake JDK whose `java -version` prints a Java 21 version.
    // The `java` that discovery reports for the JDK in [javaHome].
    private fun javaIn(javaHome: Path): String = javaHome.resolve("bin/java").toString()

    private fun createJavaHome(relativePath: String): Path {
        val javaHome = temporaryDirectory.resolve(relativePath)
        writeFakeJava(javaHome.resolve("bin/java"), "echo 'openjdk version \"21.0.2\"' >&2")
        return javaHome.toRealPath()
    }

    // A fake Java 21 JDK whose `java` adds a line to the run log each time it runs.
    private fun createCountingJavaHome(relativePath: String, runLog: Path): Path {
        val javaHome = temporaryDirectory.resolve(relativePath)
        writeFakeJava(javaHome.resolve("bin/java"), "echo run >> '$runLog'; echo 'openjdk version \"21.0.2\"' >&2")
        return javaHome.toRealPath()
    }

    private fun writeFakeJava(javaExecutable: Path, script: String) {
        Files.createDirectories(javaExecutable.parent)
        Files.writeString(javaExecutable, "#!/bin/sh\n$script\n")
        assertTrue(javaExecutable.toFile().setExecutable(true))
    }
}
