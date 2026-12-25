package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ForbiddenSuppressTest {

    private val rule = ForbiddenSuppress(Config.empty)

    @Test
    fun `reports every spelling detekt accepts for a serverhost rule`() {
        val code = """
            @Suppress("NoVar") val a = 1
            @Suppress("detekt.NoVar") val b = 1
            @Suppress("DETEKT:NoVar") val c = 1
            @Suppress("Detekt.NoVar") val d = 1
            @Suppress("DeTeKt:serverhost:NoVar") val e = 1
            @Suppress("serverhost.NoVar") val f = 1
            @Suppress("detekt:serverhost.NoVar") val g = 1
            @Suppress("serverhost") val h = 1
            @Suppress(""${'"'}NoVar""${'"'}) val i = 1
            @Suppress("NoVdetekt.ar") val j = 1
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(
            1 to "\"NoVar\"",
            2 to "\"detekt.NoVar\"",
            3 to "\"DETEKT:NoVar\"",
            4 to "\"Detekt.NoVar\"",
            5 to "\"DeTeKt:serverhost:NoVar\"",
            6 to "\"serverhost.NoVar\"",
            7 to "\"detekt:serverhost.NoVar\"",
            8 to "\"serverhost\"",
            9 to "\"\"\"NoVar\"\"\"",
            10 to "\"NoVdetekt.ar\"",
        )
    }

    @Test
    fun `reports all, detekt's style-guide rules with every instance, and their rule sets`() {
        val code = """
            @Suppress("all") val a = 1
            @Suppress("detekt:ALL") val b = 1
            @Suppress("DETEKT:ForbiddenMethodCall") val c = 1
            @Suppress("style:ForbiddenMethodCall/processBuilderOnlyInProcess") val d = 1
            @Suppress("PackageBoundary/aBoundaryAddedLater") val e = 1
            @Suppress("detekt.style") val f = 1
            @Suppress("potential-bugs:MissingPackageDeclaration") val g = 1
            @Suppress("potential-bugs") val h = 1
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(
            1 to "\"all\"",
            2 to "\"detekt:ALL\"",
            3 to "\"DETEKT:ForbiddenMethodCall\"",
            4 to "\"style:ForbiddenMethodCall/processBuilderOnlyInProcess\"",
            5 to "\"PackageBoundary/aBoundaryAddedLater\"",
            6 to "\"detekt.style\"",
            7 to "\"potential-bugs:MissingPackageDeclaration\"",
            8 to "\"potential-bugs\"",
        )
    }

    @Test
    fun `reports SuppressWarnings, file annotations and only the offending argument`() {
        val code = """
            @file:Suppress("UNCHECKED_CAST", "detekt:NoAnyType")

            @SuppressWarnings("IfElseShouldBeWhen")
            fun f() = Unit

            @kotlin.Suppress("unused", "OneTopLevelTypePerFile")
            class A
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(
            1 to "\"detekt:NoAnyType\"",
            3 to "\"IfElseShouldBeWhen\"",
            6 to "\"OneTopLevelTypePerFile\"",
        )
    }

    @Test
    fun `allows other rules and compiler warnings`() {
        val code = """
            @Suppress("UNCHECKED_CAST", "unused", "LongMethod", "detekt:complexity", "style.MagicNumber", "NoVarX")
            fun f() = Unit
        """.trimIndent()
        assertThat(rule.lint(code).reported()).isEmpty()
    }

    @Test
    fun `can't be suppressed itself`() {
        val code = """
            @Suppress("${rule.ruleName.value}", "NoVar")
            class A {
                @Suppress("all")
                var x = 1
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(
            1 to "\"ForbiddenSuppress\"",
            1 to "\"NoVar\"",
            3 to "\"all\"",
        )
    }
}
