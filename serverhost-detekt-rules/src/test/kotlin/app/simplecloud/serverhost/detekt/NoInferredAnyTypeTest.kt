package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class NoInferredAnyTypeTest {

    private val environment = createEnvironment()
    private val rule = NoInferredAnyType(Config.empty)

    // The analysed file is gone after linting, so findings are compared by line and the name in their message.
    private fun lint(code: String): List<Pair<Int, String>> = rule.lintWithContext(environment, code)
        .map { it.entity.location.source.line to it.message.substringAfter('`').substringBefore('`') }

    @Test
    fun `reports declarations inferred as Any or containing Any`() {
        val code = """
            class A(val flag: Boolean) {
                val mixed = listOf(1, "a")
                val lock = Any()
                fun pick() = when (flag) {
                    true -> 1
                    false -> "a"
                }
                fun nullable(): Any? = null
                private val hidden = listOf(1, "a")
                fun f() {
                    val local = mapOf("a" to Any())
                    val fine = listOf(1, 2)
                    val alsoFine: List<Int> = fine
                }
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(2 to "mixed", 3 to "lock", 4 to "pick", 9 to "hidden", 11 to "local")
    }

    @Test
    fun `ignores smart casts, anonymous objects and intersections Kotlin keeps for local variables`() {
        val code = """
            interface Named { val name: String }

            fun f(value: CharSequence, flag: Boolean) {
                when (value) {
                    is Named -> {
                        val named = value
                        val name = named.name
                    }
                    else -> Unit
                }
                val holder = object { val a = 1 }
                val mixed = listOf(1, "a")
            }
        """.trimIndent()
        assertThat(lint(code)).isEmpty()
    }

    @Test
    fun `reports Java Object return values`() {
        val code = """
            fun f(map: java.util.Properties) {
                val value = map.get("key")
                val text = map.getProperty("key")
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(2 to "value")
    }

    @Test
    fun `reports top-level declarations and Java Object return types`() {
        val code = """
            val probe = listOf(1, "a")

            fun probeObject(p: java.util.Properties) = p.get("x")
        """.trimIndent()
        assertThat(lint(code)).containsExactly(1 to "probe", 3 to "probeObject")
    }
}
