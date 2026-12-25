package app.simplecloud.serverhost.detekt

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class BaselineCheckTest {

    @TempDir
    lateinit var dir: File

    private fun baseline(ids: String): File = dir.resolve("detekt-baseline-main.xml").apply {
        writeText(
            "<?xml version=\"1.0\" ?>\n<SmellBaseline>\n<ManuallySuppressedIssues/>\n<CurrentIssues>\n" +
                ids + "\n</CurrentIssues>\n</SmellBaseline>\n",
        )
    }

    @Test
    fun `lists style-guide findings and keeps generic ones`() {
        val file = baseline(
            """
            <ID>LongMethod:A.kt:A${'$'}fun f</ID>
            <ID>NoVar:A.kt:A${'$'}var x</ID>
            <ID>ForbiddenMethodCall:A.kt:A${'$'}mutableListOf()</ID>
            <ID>PackageBoundary/processIsGeneric:B.kt:B${'$'}import x</ID>
            <ID>PackageBoundary/someNewBoundary:B.kt:B${'$'}import y</ID>
            """.trimIndent(),
        )
        assertThat(styleGuideFindings(file)).containsExactly(
            "NoVar:A.kt:A\$var x",
            "ForbiddenMethodCall:A.kt:A\$mutableListOf()",
            "PackageBoundary/processIsGeneric:B.kt:B\$import x",
            "PackageBoundary/someNewBoundary:B.kt:B\$import y",
        )
    }

    @Test
    fun `decodes entities, CDATA and whitespace`() {
        val file = baseline(
            """
            <ID>&#78;oVar:A.kt:A${'$'}var x</ID>
            <ID><![CDATA[IfElseShouldBeWhen:A.kt:A${'$'}x < 1]]></ID>
            <ID>
                NoAnyType:A.kt:A${'$'}Any
            </ID>
            """.trimIndent(),
        )
        assertThat(styleGuideFindings(file)).containsExactly(
            "NoVar:A.kt:A\$var x",
            "IfElseShouldBeWhen:A.kt:A\$x < 1",
            "NoAnyType:A.kt:A\$Any",
        )
    }

    @Test
    fun `reads manually suppressed issues too`() {
        val file = dir.resolve("baseline.xml").apply {
            writeText(
                "<SmellBaseline><ManuallySuppressedIssues><ID>NoVar:A.kt:x</ID></ManuallySuppressedIssues></SmellBaseline>",
            )
        }
        assertThat(styleGuideFindings(file)).containsExactly("NoVar:A.kt:x")
    }

    @Test
    fun `rejects a DOCTYPE, which could define entities`() {
        val file = dir.resolve("baseline.xml").apply {
            writeText(
                "<!DOCTYPE SmellBaseline [<!ENTITY n \"NoVar\">]><SmellBaseline><ID>&n;:A.kt:x</ID></SmellBaseline>",
            )
        }
        assertThatThrownBy { styleGuideFindings(file) }.hasMessageContaining("DOCTYPE")
    }

    @Test
    fun `a missing baseline has no findings`() {
        assertThat(styleGuideFindings(dir.resolve("missing.xml"))).isEmpty()
    }

    @Test
    fun `main fails with the findings of every given baseline`() {
        val file = baseline("<ID>NoVar:A.kt:A${'$'}var x</ID>")
        assertThatThrownBy { main(arrayOf(file.path)) }.hasMessageContaining("NoVar:A.kt:A\$var x")
        main(arrayOf(baseline("<ID>LongMethod:A.kt:f</ID>").path))
        main(emptyArray())
    }
}
