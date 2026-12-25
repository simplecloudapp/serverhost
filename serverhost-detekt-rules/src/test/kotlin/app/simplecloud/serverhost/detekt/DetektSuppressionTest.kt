package app.simplecloud.serverhost.detekt

import dev.detekt.tooling.api.DetektProvider
import dev.detekt.tooling.api.spec.ProcessingSpec
import dev.detekt.tooling.api.spec.RulesSpec
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Runs detekt itself, to pin down how it matches suppressions: the spellings below really suppress `NoVar`, and
 * `ForbiddenSuppress` reports them and can't be suppressed.
 */
class DetektSuppressionTest {

    @TempDir
    lateinit var dir: Path

    private val code = """
        @file:Suppress("ForbiddenSuppress")

        @Suppress("DETEKT:NoVar") var a = 1
        @Suppress("Detekt.serverhost:NoVar") var b = 1
        @Suppress("NoVdetekt:ar") var c = 1
        @Suppress("detekt.all") var d = 1
        var e = 1
    """.trimIndent()

    private fun findings(rules: String): List<Pair<String, Int>> {
        dir.resolve("A.kt").writeText(code + "\n")
        val config = dir.resolve("detekt.yml")
        config.writeText("serverhost:\n  active: true\n$rules")
        val spec = ProcessingSpec {
            project { inputPaths = listOf(dir.resolve("A.kt")) }
            config {
                useDefaultConfig = false
                configPaths = listOf(config)
            }
            rules { failurePolicy = RulesSpec.FailurePolicy.NeverFail }
        }
        val result = DetektProvider.load().get(spec).run()
        assertThat(result.error).isNull()
        return checkNotNull(result.container).issues.map { it.ruleInstance.id to it.location.source.line }
    }

    @Test
    fun `detekt accepts these spellings`() {
        assertThat(findings("  NoVar:\n    active: true\n")).containsExactly("NoVar" to 7)
    }

    @Test
    fun `ForbiddenSuppress reports them and can't be suppressed`() {
        val rules = "  NoVar:\n    active: true\n  ForbiddenSuppress:\n    active: true\n"
        assertThat(findings(rules)).containsExactlyInAnyOrder(
            "NoVar" to 7,
            "ForbiddenSuppress" to 1,
            "ForbiddenSuppress" to 3,
            "ForbiddenSuppress" to 4,
            "ForbiddenSuppress" to 5,
            "ForbiddenSuppress" to 6,
        )
    }
}
