package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.TestConfig
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PackageBoundaryTest {

    private val environment = createEnvironment()

    private val rule = PackageBoundary(
        TestConfig(
            "forbidden" to listOf(
                mapOf("value" to "app.server", "reason" to "no servers"),
                "app.launcher.Command",
            ),
        ),
    )

    private val server = """
        package app.server

        class Server(val name: String)

        fun findServer(): Server = Server("a")
    """.trimIndent()

    private val deployment = """
        package app.server.deployment

        class Plan
    """.trimIndent()

    private val launcher = """
        package app.launcher

        class Command(val port: Int)

        class Other
    """.trimIndent()

    // Allowed declarations that lead to forbidden ones.
    private val shared = """
        package app.shared

        import app.server.Server

        typealias ServerAlias = Server
        typealias ServerList = List<Server>

        fun lookUp(): Server = Server("b")

        fun consume(server: Server) = Unit

        class Holder {
            operator fun get(index: Int): Server = Server("c")

            operator fun plus(other: Holder): Server = Server("d")

            operator fun unaryMinus(): Server = Server("e")

            operator fun component1(): Server = Server("f")
        }
    """.trimIndent()

    private fun lint(code: String, rule: PackageBoundary = this.rule): List<Pair<Int, String>> =
        rule.lintWithContext(environment, code, server, deployment, launcher, shared).reportedIn(code)

    @Test
    fun `reports typealiases, star imports, qualified names and inferred types`() {
        val code = """
            package app.process

            import app.server.*
            import app.shared.ServerAlias
            import app.shared.ServerList
            import app.shared.lookUp

            class A(val alias: ServerAlias, val list: List<ServerAlias>) {
                val qualified = app.server.deployment.Plan()
                val star = findServer()
                val inferred = lookUp()
                fun name() = alias.name
                fun printed() = println(lookUp())
                val reference = ::findServer
                val type = Server::class
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            3 to "import app.server.*",
            4 to "ServerAlias",
            5 to "ServerList",
            8 to "ServerAlias",
            8 to "ServerAlias",
            9 to "Plan",
            10 to "findServer",
            11 to "lookUp()",
            12 to "alias",
            12 to "name",
            13 to "lookUp()",
            14 to "findServer",
            15 to "Server",
        )
    }

    @Test
    fun `reports operators, callable references and destructuring with a forbidden type`() {
        val code = """
            package app.process

            import app.shared.Holder
            import app.shared.consume

            class B(val holder: Holder) {
                val first = holder[0]
                val sum = holder + holder
                val negated = -holder
                val getter = holder::get
                val consumer = ::consume

                fun destructure() {
                    val (server) = holder
                }
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            7 to "holder[0]",
            8 to "holder + holder",
            9 to "-holder",
            10 to "holder::get",
            11 to "::consume",
            14 to "server",
        )
    }

    @Test
    fun `reports a forbidden class and its members but not the rest of its package`() {
        val code = """
            package app.process

            import app.launcher.Command
            import app.launcher.Other

            fun port(command: Command, other: Other) = command.port

            val literal = app.launcher.Command::class
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            3 to "Command",
            6 to "Command",
            6 to "command",
            6 to "port",
            8 to "Command",
        )
    }

    @Test
    fun `allows everything else`() {
        val code = """
            package app.process

            import app.launcher.Other
            import app.shared.*

            class A(val other: Other) {
                val names: List<String> = listOf(other.toString())
            }
        """.trimIndent()
        assertThat(lint(code)).isEmpty()
    }

    @Test
    fun `the message names the entry and its reason`() {
        val code = """
            package app.process

            val server = app.server.findServer()
        """.trimIndent()
        assertThat(rule.lintWithContext(environment, code, server).map { it.message }).containsExactly(
            "`app.server` is outside this package boundary: no servers",
        )
    }

    @Test
    fun `reports nothing without forbidden entries`() {
        assertThat(lint("val server = app.server.findServer()", PackageBoundary(Config.empty))).isEmpty()
    }
}
