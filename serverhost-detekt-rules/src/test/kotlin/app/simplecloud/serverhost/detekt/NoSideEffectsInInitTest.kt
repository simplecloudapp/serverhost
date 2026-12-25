package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class NoSideEffectsInInitTest {

    private val environment = createEnvironment()
    private val rule = NoSideEffectsInInit(Config.empty)

    // Declarations the examples share. The examples must compile: lintWithContext fails on compilation errors.
    private val stubs = """
        class Bus {
            fun register(target: Any?): Int = 0
            fun subscribe(subject: String): Int = 0
            fun addListener(target: Any?) = Unit
            fun on(handler: (String) -> Unit) = Unit
        }

        class Registry {
            fun register(name: String): Runnable = Runnable { }
        }

        class Call {
            fun enqueue(callback: () -> Unit) = Unit
        }
    """.trimIndent()

    private fun lint(code: String, rule: NoSideEffectsInInit = this.rule): List<Pair<Int, String>> =
        rule.lintWithContext(environment, code, stubs).reportedIn(code)

    @Test
    fun `reports calls other than preconditions`() {
        val code = """
            class A(val x: Int) {
                init {
                    require(x > 0)
                    start()
                }

                fun start() {}
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(4 to "start()")
    }

    @Test
    fun `reports calls in secondary constructor bodies`() {
        val code = """
            class A(val x: Int) {
                constructor(text: String) : this(text.length) {
                    require(text.isNotEmpty())
                    register(this)
                }
            }

            fun register(a: A) {}
        """.trimIndent()
        assertThat(lint(code)).containsExactly(4 to "register(this)")
    }

    @Test
    fun `allows precondition checks`() {
        val code = """
            class A(val x: Int?) {
                init {
                    requireNotNull(x)
                    check(x > 0) { "x must be positive" }
                    kotlin.require(x < 10)
                }
            }
        """.trimIndent()
        assertThat(lint(code)).isEmpty()
    }

    @Test
    fun `allows precondition checks inside forEach`() {
        val code = """
            class A(val roots: List<String>) {
                init {
                    roots.forEach { root ->
                        require(root.isNotBlank()) { "blank root" }
                        check(root.length < 100)
                    }
                }
            }
        """.trimIndent()
        assertThat(lint(code)).isEmpty()
    }

    @Test
    fun `reports forEach that does more than checking`() {
        val code = """
            class A(val roots: List<String>) {
                init {
                    roots.forEach { root ->
                        require(root.isNotBlank())
                        println(root)
                    }
                }
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(3 to "roots.forEach { root ->")
    }

    @Test
    fun `reports side effects nested inside preconditions`() {
        val code = """
            class A(val bus: MutableList<A>, val nats: Nats) {
                init {
                    require(bus.add(this))
                    check(nats.subscribe("subject") != null)
                }
            }

            class Nats {
                fun subscribe(subject: String): Nats? = this
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(3 to "add(this)", 4 to "subscribe(\"subject\")")
    }

    @Test
    fun `reports side effects in delegation call arguments`() {
        val code = """
            open class Base(val length: Int)

            class A(length: Int) : Base(length.also { println(it) }) {
                constructor(s: String) : this(s.also { println(it) }.length)
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(3 to "println(it)", 4 to "println(it)")
    }

    @Test
    fun `reports property initializers that start work or register callbacks`() {
        val code = """
            import kotlinx.coroutines.CoroutineScope
            import kotlinx.coroutines.launch

            class A(val scope: CoroutineScope, val nats: Connection, val bus: MutableList<A>) {
                val sub = nats.subscribe("subject") { }
                val job = scope.launch { }
                val registered = bus.add(this)
                val worker = Thread { }.also { it.start() }

                companion object {
                    val hook = Runtime.getRuntime().addShutdownHook(Thread { })
                }
            }

            class Connection {
                fun subscribe(subject: String, handler: (String) -> Unit) = Unit
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            5 to "subscribe(\"subject\") { }",
            6 to "launch { }",
            7 to "add(this)",
            8 to "start()",
            11 to "addShutdownHook(Thread { })",
        )
    }

    @Test
    fun `allows pure property initializers`() {
        val code = """
            class A(val dir: java.io.File, val items: List<Int>) {
                val logger = java.util.logging.Logger.getLogger(A::class.java.name)
                val config = Config(dir.resolve("config.yml"))
                val names = buildList { add("a") }
                val doubled = items.map { it * 2 }.filter { it > 2 }
                val cache = java.util.concurrent.ConcurrentHashMap<String, Int>()
                val view = View(this)
                val expensive by lazy { register(this) }
                val callback: () -> Unit = { register(this) }
                val listener = object : Runnable {
                    override fun run() = register(this@A)
                }

                fun register(a: A) = Unit
            }

            class Config(val file: java.io.File)
            class View(val a: A)
        """.trimIndent()
        assertThat(lint(code)).isEmpty()
    }

    @Test
    fun `ignores top-level properties and local variables`() {
        val code = """
            val greeting = println("top-level")

            fun f() {
                val local = println("local")
            }
        """.trimIndent()
        assertThat(lint(code)).isEmpty()
    }

    @Test
    fun `reports flows shared in a scope, async Java work, enqueued calls and timers`() {
        val code = """
            import java.util.Timer
            import java.util.concurrent.CompletableFuture
            import kotlinx.coroutines.CoroutineScope
            import kotlinx.coroutines.flow.Flow
            import kotlinx.coroutines.flow.SharingStarted
            import kotlinx.coroutines.flow.shareIn
            import kotlinx.coroutines.flow.stateIn

            class A(val events: Flow<Int>, val scope: CoroutineScope, val call: Call, val callback: () -> Unit) {
                val shared = events.shareIn(scope, SharingStarted.Eagerly)
                val state = events.stateIn(scope, SharingStarted.Eagerly, 0)
                val future = CompletableFuture.supplyAsync { 1 }
                val done = CompletableFuture.runAsync { }
                val queued = call.enqueue(callback)
                val timer = Timer()
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            10 to "shareIn(scope, SharingStarted.Eagerly)",
            11 to "stateIn(scope, SharingStarted.Eagerly, 0)",
            12 to "supplyAsync { 1 }",
            13 to "runAsync { }",
            14 to "enqueue(callback)",
            15 to "Timer()",
        )
    }

    @Test
    fun `reports side effects in constructor parameter defaults`() {
        val code = """
            import java.util.Timer
            import kotlinx.coroutines.CoroutineScope
            import kotlinx.coroutines.Job
            import kotlinx.coroutines.launch

            class A(val scope: CoroutineScope, val job: Job = scope.launch { }, val size: Int = 1) {
                constructor(scope: CoroutineScope, timer: Timer = Timer()) : this(scope, size = 2)
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(6 to "launch { }", 7 to "Timer()")
    }

    @Test
    fun `reports loops over computed values and loops that check nothing`() {
        val code = """
            class A(val config: Config) {
                init {
                    startWork().forEach { require(it > 0) }
                    config.roots.forEach { }
                    config.roots.forEach { require(it.isNotBlank()) }
                    this.config.roots.forEach { root -> check(root.length < 100) }
                }

                fun startWork(): List<Int> = emptyList()
            }

            class Config(val roots: List<String>)
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            3 to "startWork().forEach { require(it > 0) }",
            4 to "config.roots.forEach { }",
        )
    }

    @Test
    fun `reports references bound to the object under construction`() {
        val code = """
            class A(val bus: Bus, val items: List<String>, val other: Other) {
                val first = bus.on(::handle)
                val second = bus.on(this::handle)
                val third = bus.on(other::handle)
                val trimmed = items.map(String::trim)
                val formatted = items.map(::topLevel)
                val view = View(::handle)

                fun handle(event: String) = Unit
            }

            class Other {
                fun handle(event: String) = Unit
            }

            class View(val handler: (String) -> Unit)

            fun topLevel(text: String) = text
        """.trimIndent()
        assertThat(lint(code)).containsExactly(2 to "on(::handle)", 3 to "on(this::handle)")
    }

    @Test
    fun `treats a bound reference passed to an inline function like a lambda`() {
        val code = """
            class A(val items: List<String>) {
                val formatted = items.map(::format)
                val alsoFormatted = items.map { format(it) }
                val checked = items.filter(this::isValid)
                val stored = items.asSequence().map(::format)
                val printed = items.forEach(::println)

                fun format(item: String) = item.trim()
                fun isValid(item: String) = item.isNotEmpty()
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(5 to "map(::format)", 6 to "::println")
    }

    @Test
    fun `reports side effects inside precondition arguments and interface delegates`() {
        val code = """
            import java.io.File

            class A(val dir: File, val registry: Registry) : Runnable by registry.register("a"), Comparable<A> by Order() {
                init {
                    require(dir.mkdirs())
                    check(dir.resolve("x").createNewFile()) { "exists" }
                    require(dir.isDirectory)
                }
            }

            class Order : Comparable<A> {
                override fun compareTo(other: A) = 0
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            3 to "register(\"a\")",
            5 to "mkdirs()",
            6 to "createNewFile()",
        )
    }

    @Test
    fun `reports writing files, publishing and sending in initializers`() {
        val code = """
            import java.nio.file.Path
            import kotlin.io.path.createDirectories
            import kotlin.io.path.writeText
            import kotlinx.coroutines.channels.Channel

            class A(val root: Path, val nats: Connection, val channel: Channel<Int>) {
                val dir = root.resolve("data").createDirectories()
                val written = root.resolve("a").writeText("a")
                val published = nats.publish("subject", "x")
                val sent = channel.trySend(1)
            }

            class Connection {
                fun publish(subject: String, data: String) = Unit
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            7 to "createDirectories()",
            8 to "writeText(\"a\")",
            9 to "publish(\"subject\", \"x\")",
            10 to "trySend(1)",
        )
    }

    @Test
    fun `treats lambdas stored by constructors, flow builders or in properties as deferred`() {
        val code = """
            import kotlinx.coroutines.CoroutineExceptionHandler
            import kotlinx.coroutines.channels.awaitClose
            import kotlinx.coroutines.flow.callbackFlow
            import kotlinx.coroutines.flow.channelFlow
            import kotlinx.coroutines.flow.flow

            class A(val bus: Bus) {
                val worker = Thread { bus.register(this) }
                val labeled = Thread(work@{ println("later") })
                val task = Runnable { println("later") }
                val handler = CoroutineExceptionHandler { _, _ -> println("failed") }
                val events = flow { emit(bus.register(this)) }
                val channel = channelFlow<Int> { send(bus.subscribe("a")) }
                val callbacks = callbackFlow<Int> { bus.addListener(this); awaitClose() }
                val callback = ({ bus.register(this) })
                val labeledCallback = cb@{ bus.register(this) }
                val now = run { println("now") }
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(17 to "println(\"now\")")
    }

    @Test
    fun `treats stored callable references like stored lambdas`() {
        val code = """
            import java.nio.file.Files
            import java.nio.file.Path

            class A(val delete: (Path) -> Unit = Files::delete, val start: () -> Unit = { Thread().start() }) {
                private val deleter: (Path) -> Unit = Files::delete
                private val parenthesized: (Path) -> Unit = (Files::deleteIfExists)
                val run = listOf(Path.of("a")).forEach(Files::delete)
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(7 to "Files::delete")
    }

    @Test
    fun `reports writing files with Files and opening files and sockets`() {
        val code = """
            import java.io.File
            import java.io.FileOutputStream
            import java.io.FileWriter
            import java.net.ServerSocket
            import java.net.Socket
            import java.nio.file.Files
            import java.nio.file.Path

            data class Settings(val port: Int)

            class A(val root: Path, val file: File, val settings: Settings) {
                val written = Files.write(root, byteArrayOf())
                val text = Files.writeString(root, "a")
                val copied = Files.copy(root, root.resolve("b"))
                val moved = Files.move(root, root.resolve("c"))
                val linked = Files.createSymbolicLink(root, root.resolve("d"))
                val output = FileOutputStream(file)
                val writer = FileWriter(file)
                val server = ServerSocket(settings.port)
                val socket = Socket("localhost", settings.port)
                val changed = settings.copy(port = 1)
                val read = Files.readString(root)
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            12 to "write(root, byteArrayOf())",
            13 to "writeString(root, \"a\")",
            14 to "copy(root, root.resolve(\"b\"))",
            15 to "move(root, root.resolve(\"c\"))",
            16 to "createSymbolicLink(root, root.resolve(\"d\"))",
            17 to "FileOutputStream(file)",
            18 to "FileWriter(file)",
            19 to "ServerSocket(settings.port)",
            20 to "Socket(\"localhost\", settings.port)",
        )
    }
}
