package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import dev.detekt.test.utils.compileForTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

class PackageMatchesDirectoryTest {

    @TempDir
    lateinit var dir: Path

    private val rule = PackageMatchesDirectory(Config.empty)

    // The rule reads the file's path, so the code is written to [path] below a temporary project directory.
    private fun lint(path: String, code: String): List<String> {
        val file = dir.resolve(path).createParentDirectories()
        file.writeText(code)
        return rule.lint(compileForTest(file)).map { it.message }
    }

    @Test
    fun `allows the package of the directory below the source root`() {
        assertThat(lint("src/main/kotlin/app/server/Server.kt", "package app.server\n\nclass Server")).isEmpty()
        assertThat(lint("src/main/java/app/server/Server.kt", "package app.server\n\nclass Server")).isEmpty()
        assertThat(lint("src/main/kotlin/Main.kt", "fun main() = Unit")).isEmpty()
    }

    @Test
    fun `reports a package that only matches the end of the directory`() {
        assertThat(lint("src/main/kotlin/app/server/Server.kt", "package server\n\nclass Server")).containsExactly(
            "Declare `package app.server` to match the directory.",
        )
    }

    @Test
    fun `reports a package of another directory, a longer one and a missing one`() {
        assertThat(lint("src/main/kotlin/app/server/A.kt", "package app.process\n\nclass A")).hasSize(1)
        assertThat(lint("src/main/kotlin/app/server/B.kt", "package app.server.deployment\n\nclass B")).hasSize(1)
        assertThat(lint("src/main/kotlin/app/server/C.kt", "class C")).hasSize(1)
    }

    @Test
    fun `reports files outside the source roots`() {
        assertThat(lint("src/extra/app/server/Server.kt", "package app.server\n\nclass Server")).containsExactly(
            "Keep main sources in src/main/kotlin, where the package boundaries expect them.",
        )
    }
}
