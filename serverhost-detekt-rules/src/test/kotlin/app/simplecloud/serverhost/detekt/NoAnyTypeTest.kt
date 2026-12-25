package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class NoAnyTypeTest {

    private val rule = NoAnyType(Config.empty)

    @Test
    fun `reports Any and nullable Any types`() {
        assertThat(rule.lint("fun f(a: Any?, m: Map<String, Any>) = a as? Any").reported())
            .containsExactly(1 to "Any?", 1 to "Any", 1 to "Any")
    }

    @Test
    fun `reports parenthesized, annotated and qualified Any`() {
        val code = """
            @Target(AnnotationTarget.TYPE)
            annotation class Ann

            fun f(a: (Any)?, b: @Ann Any, c: (@Ann Any)?, d: ((kotlin.Any))) = Unit
        """.trimIndent()
        assertThat(rule.lint(code).reported())
            .containsExactly(4 to "(Any)?", 4 to "@Ann Any", 4 to "(@Ann Any)?", 4 to "((kotlin.Any))")
    }

    @Test
    fun `ignores other types named like Any`() {
        val code = """
            class Box<T>

            class AnyHolder

            class Other {
                class Any
            }

            fun f(a: AnyHolder, b: Other.Any, c: Box<String>?) = Unit
        """.trimIndent()
        assertThat(rule.lint(code).reported()).isEmpty()
    }

    @Test
    fun `allows generic upper bounds and the equals override parameter`() {
        val code = """
            fun <T : Any> f(): T? = null
            fun <T> g(): T? where T : Any = null
            class E { override fun equals(other: Any?): Boolean = false }
        """.trimIndent()
        assertThat(rule.lint(code).reported()).isEmpty()
    }

    @Test
    fun `reports Any inside equals bodies and in equals functions that do not override`() {
        val code = """
            class E {
                override fun equals(other: Any?): Boolean {
                    val copy: Any? = other
                    return copy === this
                }
            }
            fun equals(other: Any?): Boolean = false
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(3 to "Any?", 7 to "Any?")
    }

    @Test
    fun `reports java lang Object, also unqualified`() {
        val code = """
            fun f(a: java.lang.Object, b: Object?, c: List<Object>) = Unit
        """.trimIndent()
        assertThat(rule.lint(code).reported())
            .containsExactly(1 to "java.lang.Object", 1 to "Object?", 1 to "Object")
    }

    @Test
    fun `ignores another class imported as Object`() {
        val code = """
            import java.io.File as Object

            fun f(a: Object, b: java.lang.Object) = Unit
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(3 to "java.lang.Object")
    }

    @Test
    fun `reports import aliases of Any and Object and their use`() {
        val code = """
            import kotlin.Any as Anything
            import java.lang.Object as JObject
            import java.io.File as Path

            fun f(a: Anything, b: JObject?, c: Path) = Unit
        """.trimIndent()
        assertThat(rule.lint(code).reported()).containsExactly(
            1 to "import kotlin.Any as Anything",
            2 to "import java.lang.Object as JObject",
            5 to "Anything",
            5 to "JObject?",
        )
    }
}
