package app.simplecloud.serverhost.detekt

import dev.detekt.tooling.api.AnalysisMode
import dev.detekt.tooling.api.DetektProvider
import dev.detekt.tooling.api.spec.ProcessingSpec
import dev.detekt.tooling.api.spec.RulesSpec
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.toPath
import kotlin.io.path.writeText

/**
 * Runs detekt the way `detektMain` does (detekt's defaults, config/detekt/detekt.yml, type resolution) on small
 * projects, to check what the shared configuration enforces.
 */
class DetektRunTest {

    @TempDir
    lateinit var dir: Path

    private val root = "src/main/kotlin/app/simplecloud/serverhost/runtime"

    // The style-guide findings as `rule id` to `file:line`, the file relative to [dir].
    private fun findings(files: Map<String, String>): List<Pair<String, String>> {
        files.forEach { (path, code) ->
            dir.resolve(path).createParentDirectories().writeText(code.trimIndent() + "\n")
        }
        val spec = ProcessingSpec {
            project {
                basePath = dir
                inputPaths = listOf(dir)
                analysisMode = AnalysisMode.full
            }
            compiler {
                jdkHome = Path(System.getProperty("java.home"))
                classpath = listOf(KotlinVersion::class.java.protectionDomain.codeSource.location.toURI().toPath())
            }
            config {
                useDefaultConfig = true
                configPaths = listOf(Path(System.getProperty("detektConfig")))
            }
            rules { failurePolicy = RulesSpec.FailurePolicy.NeverFail }
        }
        val result = DetektProvider.load().get(spec).run()
        assertThat(result.error).isNull()
        return checkNotNull(result.container).issues
            .filter { StyleGuideRules.contains(it.ruleInstance.id) }
            .map {
                it.ruleInstance.id to "${it.location.path.invariantSeparatorsPathString}:${it.location.source.line}"
            }
    }

    @Test
    fun `a file's package is exactly its directory and can't be suppressed`() {
        val files = mapOf(
            "$root/process/NoPackage.kt" to "class NoPackage",
            "$root/process/Misplaced.kt" to """
                @file:Suppress("PackageMatchesDirectory")

                package app.simplecloud.serverhost.runtime.server

                class Misplaced
            """,
            "$root/server/Suffix.kt" to """
                package server

                class Suffix
            """,
        )
        assertThat(findings(files)).containsExactlyInAnyOrder(
            "MissingPackageDeclaration" to "$root/process/NoPackage.kt:1",
            "PackageMatchesDirectory" to "$root/process/NoPackage.kt:1",
            "ForbiddenSuppress" to "$root/process/Misplaced.kt:1",
            "PackageMatchesDirectory" to "$root/server/Suffix.kt:1",
        )
    }

    @Test
    fun `a package boundary sees through a typealias declared outside it`() {
        val files = mapOf(
            "$root/server/Server.kt" to """
                package app.simplecloud.serverhost.runtime.server

                class Server
            """,
            "$root/util/Aliases.kt" to """
                package app.simplecloud.serverhost.runtime.util

                import app.simplecloud.serverhost.runtime.server.Server

                typealias ServerAlias = Server
            """,
            "$root/process/Host.kt" to """
                package app.simplecloud.serverhost.runtime.process

                import app.simplecloud.serverhost.runtime.util.ServerAlias

                class Host(val server: ServerAlias)
            """,
        )
        assertThat(findings(files)).containsExactlyInAnyOrder(
            "PackageBoundary/processIsGeneric" to "$root/process/Host.kt:3",
            "PackageBoundary/processIsGeneric" to "$root/process/Host.kt:5",
        )
    }

    @Test
    fun `Java factories of mutable collections are forbidden`() {
        val files = mapOf(
            "$root/Collections.kt" to """
                package app.simplecloud.serverhost.runtime

                import java.time.DayOfWeek
                import java.util.Arrays
                import java.util.EnumSet
                import java.util.stream.Collectors
                import java.util.stream.Stream

                val none = EnumSet.noneOf(DayOfWeek::class.java)
                val some = EnumSet.of(DayOfWeek.MONDAY)
                val all = EnumSet.allOf(DayOfWeek::class.java)
                val copy = EnumSet.copyOf(listOf(DayOfWeek.MONDAY))
                val range = EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)
                val rest = EnumSet.complementOf(some)
                val array = Arrays.asList(1, 2)
                val list = Stream.of(1).collect(Collectors.toList())
                val set = Stream.of(1).collect(Collectors.toSet())
                val map = Stream.of(1).collect(Collectors.toMap({ it }, { it }))
                val collection = Stream.of(1).collect(Collectors.toCollection { java.util.TreeSet<Int>() })
                val fine = Stream.of(1).toList()

                // `Properties` is allowed as a local at the parse boundary, converted to an immutable map right away.
                fun parse(text: String): Map<String, String> {
                    val properties = java.util.Properties()
                    properties.load(text.reader())
                    return properties.stringPropertyNames().associateWith(properties::getProperty)
                }
            """,
        )
        // NoMutableStateInObject reports the top-level properties holding mutable collections as well.
        val calls = findings(files).filter { it.first == "ForbiddenMethodCall" }.map { it.second }
        assertThat(calls).containsExactly(
            "$root/Collections.kt:9",
            "$root/Collections.kt:10",
            "$root/Collections.kt:11",
            "$root/Collections.kt:12",
            "$root/Collections.kt:13",
            "$root/Collections.kt:14",
            "$root/Collections.kt:15",
            "$root/Collections.kt:16",
            "$root/Collections.kt:17",
            "$root/Collections.kt:18",
            "$root/Collections.kt:19",
            "$root/Collections.kt:19",
        )
    }

    @Test
    fun `mutable collections can't be created as a superclass either`() {
        val files = mapOf(
            "$root/Subclasses.kt" to """
                package app.simplecloud.serverhost.runtime

                class Names : ArrayList<String>()

                fun counts(): Map<String, Int> = object : java.util.LinkedHashMap<String, Int>() {}

                fun queue(): Collection<Int> = object : java.util.PriorityQueue<Int>() {}
            """,
        )
        assertThat(findings(files)).containsExactlyInAnyOrder(
            "ForbiddenSuperclass" to "$root/Subclasses.kt:3",
            "ForbiddenSuperclass" to "$root/Subclasses.kt:5",
            "ForbiddenSuperclass" to "$root/Subclasses.kt:7",
        )
    }
}
