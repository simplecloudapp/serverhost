package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class NoVarTest {

    private val code = """
        var a = 1

        class B {
            val c = 2
            var d = 3

            fun e() {
                var f = 4
            }
        }
    """.trimIndent()

    @Test
    fun `reports every var`() {
        assertThat(NoVar(Config.empty).lint(code).reported()).containsExactly(
            1 to "var a = 1",
            5 to "var d = 3",
            8 to "var f = 4",
        )
    }

    @Test
    fun `reports constructor properties declared with var`() {
        val constructor = """
            class State(var value: Int, val name: String, count: Int)
        """.trimIndent()
        assertThat(NoVar(Config.empty).lint(constructor).reported()).containsExactly(1 to "var value: Int")
    }

    @Test
    fun `reports mutable destructuring declarations`() {
        val destructuring = """
            fun f() {
                var (a, b) = 1 to 2
                val (c, d) = 3 to 4
                for ((key, value) in mapOf(1 to 2)) {}
            }
        """.trimIndent()
        assertThat(NoVar(Config.empty).lint(destructuring).reported()).containsExactly(2 to "var (a, b) = 1 to 2")
    }
}
