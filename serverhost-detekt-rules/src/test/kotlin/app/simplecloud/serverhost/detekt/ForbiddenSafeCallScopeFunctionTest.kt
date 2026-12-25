package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ForbiddenSafeCallScopeFunctionTest {

    private val rule = ForbiddenSafeCallScopeFunction(Config.empty)

    @Test
    fun `reports safe-call scope functions`() {
        val code = """
            fun f(a: String?) {
                a?.let { println(it) }
                a?.takeIf { it.isNotEmpty() }
                a?.apply { length }
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(2 to "a", 3 to "a", 4 to "a")
    }

    @Test
    fun `reports runCatching, ifEmpty and ifBlank`() {
        val code = """
            fun f(a: String?, b: List<String>?) {
                a?.runCatching { toInt() }
                b?.ifEmpty { null }
                a?.ifBlank { null }
                b?.forEach { println(it) }
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(2 to "a", 3 to "b", 4 to "a")
    }

    @Test
    fun `ignores non-safe calls and safe calls of other functions`() {
        val code = """
            fun f(a: String?, b: String) {
                b.let { println(it) }
                a?.length
                a?.trim()
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).isEmpty()
    }

    @Test
    fun `reports function references and ignores same-named methods without a function argument`() {
        val code = """
            fun f(a: String?, runnable: Runnable?, transform: java.util.function.Function<String, String>?) {
                a?.let(::println)
                runnable?.run()
                transform?.apply("x")
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(2 to "a")
    }

    @Test
    fun `reports parenthesized, named and labeled lambdas`() {
        val code = """
            fun f(a: String?) {
                a?.let({ it.length })
                a?.let(block = { it.length })
                a?.also(log@{ return@log })
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(2 to "a", 3 to "a", 4 to "a")
    }

    @Test
    fun `reports annotated lambdas, function variables and bound references`() {
        val code = """
            @Target(AnnotationTarget.EXPRESSION)
            @Retention(AnnotationRetention.SOURCE)
            annotation class Ann

            fun f(a: String?, block: (String) -> Unit, checks: Checks) {
                a?.let @Ann { it.length }
                a?.let(block)
                a?.also((block))
                a?.takeIf(checks.notEmpty)
                a?.let(checks::print)
            }

            class Checks(val notEmpty: (String) -> Boolean) {
                fun print(text: String) = Unit
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(6 to "a", 7 to "a", 8 to "a", 9 to "a", 10 to "a")
    }

    @Test
    fun `ignores literal arguments and calls with more than one argument`() {
        val code = """
            fun f(a: String?, transform: java.util.function.Function<Int, Int>?, pair: Pair?) {
                transform?.apply(1)
                pair?.run(1, 2)
            }

            class Pair {
                fun run(a: Int, b: Int) = Unit
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).isEmpty()
    }

    @Test
    fun `reports backticked names`() {
        val code = """
            fun f(a: String?) {
                a?.`let` { it.length }
                a?.`takeIf`(String::isNotEmpty)
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(2 to "a", 3 to "a")
    }
}
