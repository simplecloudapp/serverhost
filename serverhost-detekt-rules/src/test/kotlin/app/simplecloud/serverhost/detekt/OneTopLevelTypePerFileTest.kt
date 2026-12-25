package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OneTopLevelTypePerFileTest {

    private val rule = OneTopLevelTypePerFile(Config.empty)

    @Test
    fun `reports every top-level type after the first`() {
        assertThat(rule.lint("class A\ninterface B\nobject C\nfun x() = 1").reported())
            .containsExactly(2 to "interface B", 3 to "object C")
    }

    @Test
    fun `allows nested types and top-level functions`() {
        val code = """
            sealed class Result {
                data class Success(val value: Int) : Result()
                data class Failure(val message: String) : Result()
            }

            fun Result.isSuccess() = this is Result.Success
        """.trimIndent()
        assertThat(rule.lint(code).reported()).isEmpty()
    }
}
