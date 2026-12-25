package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.core.config.YamlConfig
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ForbiddenSuperclassTest {

    private val environment = createEnvironment()

    // The rule reads `style>ForbiddenMethodCall` of the configuration it is part of.
    private val config = YamlConfig.load(
        """
        style:
          ForbiddenMethodCall:
            methods:
              - value: 'java.util.ArrayList.<init>'
                reason: 'Use immutable collections.'
              - 'java.util.HashMap.<init>'
              - value: 'java.math.BigDecimal.<init>(kotlin.String)'
                reason: 'Only this constructor is forbidden.'
              - 'kotlin.collections.mutableListOf'
              - value: 'java.util.LinkedList.<init>'
        """.trimIndent().reader(),
    )

    private val rule = ForbiddenSuperclass(config.subConfig("serverhost").subConfig("ForbiddenSuperclass"))

    @Test
    fun `reports classes and object expressions extending a class whose constructor is forbidden`() {
        val code = """
            import java.math.BigDecimal
            import java.util.concurrent.ConcurrentHashMap

            class Names : ArrayList<String>()
            class JavaNames : java.util.ArrayList<String>(listOf("a"))
            val counts = object : HashMap<String, Int>() {}
            abstract class Amount : BigDecimal("1")
            class Shared : ConcurrentHashMap<String, Int>()
            class Failure : Exception("x")
            class Delegating : List<String> by listOf("a")
        """.trimIndent()
        assertThat(rule.lintWithContext(environment, code).reportedIn(code)).containsExactly(
            4 to "ArrayList<String>()",
            5 to "java.util.ArrayList<String>(listOf(\"a\"))",
            6 to "HashMap<String, Int>()",
        )
    }

    @Test
    fun `the message names the class and the reason of its entry`() {
        val code = "class Names : ArrayList<String>()"
        assertThat(rule.lintWithContext(environment, code).map { it.message }).containsExactly(
            "Don't extend `java.util.ArrayList`: Use immutable collections.",
        )
    }

    @Test
    fun `the message of an entry without a reason says that the constructor is forbidden`() {
        val code = """
            class Names : java.util.LinkedList<String>()
            class Counts : HashMap<String, Int>()
        """.trimIndent()
        assertThat(rule.lintWithContext(environment, code).map { it.message }).containsExactly(
            "Don't extend `java.util.LinkedList`: its constructor is forbidden.",
            "Don't extend `java.util.HashMap`: its constructor is forbidden.",
        )
    }

    @Test
    fun `reports nothing without a ForbiddenMethodCall configuration`() {
        val code = "class Names : ArrayList<String>()"
        assertThat(ForbiddenSuperclass(Config.empty).lintWithContext(environment, code)).isEmpty()
    }
}
