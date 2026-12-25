package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class IfElseShouldBeWhenTest {

    private val rule = IfElseShouldBeWhen(Config.empty)

    @Test
    fun `reports if-else`() {
        assertThat(rule.lint("fun f(x: Int) = if (x > 0) 1 else 2").reported()).containsExactly(1 to "x > 0")
    }

    @Test
    fun `reports an else-if chain once`() {
        val code = """
            fun f(x: Int): Int {
                return if (x == 1) 1 else if (x == 2) 2 else 3
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(2 to "x == 1")
    }

    @Test
    fun `allows guard clauses without else`() {
        val code = """
            fun f(x: Int): Int {
                if (x < 0) return 0
                return x
            }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).isEmpty()
    }
}
