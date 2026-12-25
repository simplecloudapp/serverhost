package app.simplecloud.serverhost.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class NoMutableStateInObjectTest {

    private val environment = createEnvironment()
    private val rule = NoMutableStateInObject(Config.empty)
    private val okHttp = "package okhttp3\n\nclass OkHttpClient"

    // The analysed file is gone after linting, so findings are compared by line and the name in their message.
    private fun lint(code: String): List<Pair<Int, String>> = rule.lintWithContext(environment, code, okHttp)
        .map { it.entity.location.source.line to it.message.substringAfter('`').substringBefore('`') }

    @Test
    fun `reports mutable state in objects`() {
        val code = """
            import java.util.concurrent.ConcurrentHashMap
            import java.util.concurrent.Executors
            import java.util.concurrent.atomic.AtomicReference
            import java.util.concurrent.locks.ReentrantLock
            import kotlinx.coroutines.CoroutineScope
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.Job
            import kotlinx.coroutines.flow.MutableStateFlow
            import okhttp3.OkHttpClient

            object Registry {
                var count = 0
                val cache = ConcurrentHashMap<String, Int>()
                val current = AtomicReference("a")
                val lock = Any()
                val reentrant = ReentrantLock()
                val pool = Executors.newFixedThreadPool(2)
                val scope = CoroutineScope(Dispatchers.IO)
                val jobs: Map<String, Job> = emptyMap()
                val state = MutableStateFlow(0)
                val client = OkHttpClient()
                val worker = Thread { }
                val builder = StringBuilder()
                val settings by lazy { "loaded" }
                val names: List<String> = java.util.ArrayList()
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            12 to "count",
            13 to "cache",
            14 to "current",
            15 to "lock",
            16 to "reentrant",
            17 to "pool",
            18 to "scope",
            19 to "jobs",
            20 to "state",
            21 to "client",
            22 to "worker",
            23 to "builder",
            24 to "settings",
            25 to "names",
        )
    }

    @Test
    fun `reports companion objects, enum classes and top-level properties`() {
        val code = """
            import java.util.concurrent.atomic.AtomicInteger

            val counter = AtomicInteger()

            class A {
                companion object {
                    val instances = AtomicInteger()
                }
            }

            enum class Mode {
                ON;

                val switches = AtomicInteger()
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(3 to "counter", 7 to "instances", 14 to "switches")
    }

    @Test
    fun `reports lazy values however they are written`() {
        val code = """
            object Lazily {
                val a by kotlin.lazy { 1 }
                val b: Lazy<Int> = lazy { 2 }
                val c by lazyOf(3)
                val d = lazy(LazyThreadSafetyMode.NONE) { 4 }
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(2 to "a", 3 to "b", 4 to "c", 5 to "d")
    }

    @Test
    fun `reports state in enum entry bodies`() {
        val code = """
            import java.util.concurrent.atomic.AtomicInteger

            enum class Mode {
                ON {
                    val switches = AtomicInteger()
                    override fun label() = "on"
                },
                OFF;

                open fun label() = "off"
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(5 to "switches")
    }

    @Test
    fun `reports thread locals, futures and random number generators`() {
        val code = """
            import java.security.SecureRandom
            import java.util.concurrent.CompletableFuture
            import java.util.concurrent.Future
            import kotlin.random.Random

            object Holder {
                val local = ThreadLocal.withInitial { 0 }
                val done = CompletableFuture<Unit>()
                val pending: Future<Int>? = null
                val random = Random(42)
                val javaRandom = java.util.Random()
                val secureRandom = SecureRandom()
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            7 to "local",
            8 to "done",
            9 to "pending",
            10 to "random",
            11 to "javaRandom",
            12 to "secureRandom",
        )
    }

    @Test
    fun `reports objects and enum classes that are mutable state through a supertype or delegate`() {
        val code = """
            import java.util.concurrent.ConcurrentHashMap
            import java.util.concurrent.CopyOnWriteArrayList

            object Registry : MutableList<String> by CopyOnWriteArrayList()

            object Cache : ConcurrentHashMap<String, Int>()

            object Names : List<String> by CopyOnWriteArrayList()

            class Holder {
                companion object Shared : ConcurrentHashMap<String, Int>()
            }

            enum class Mode : MutableCollection<String> by CopyOnWriteArrayList() {
                ON,
            }
        """.trimIndent()
        assertThat(lint(code)).containsExactly(
            4 to "Registry",
            6 to "Cache",
            8 to "Names",
            11 to "Shared",
            14 to "Mode",
        )
    }

    @Test
    fun `reports state in the properties of enum class constructors`() {
        val code = """
            import java.util.concurrent.atomic.AtomicInteger

            enum class Mode(val items: MutableList<String>, val counter: AtomicInteger, var label: String, size: Int) {
                ON(mutableListOf(), AtomicInteger(), "on", 1),
            }

            class Plain(val items: MutableList<String>)
        """.trimIndent()
        assertThat(lint(code)).containsExactly(3 to "items", 3 to "counter", 3 to "label")
    }

    @Test
    fun `allows constants, immutable data and state in classes`() {
        val code = """
            import java.util.concurrent.atomic.AtomicInteger
            import kotlinx.coroutines.Dispatchers

            data class Point(val x: Int)

            object Defaults {
                const val NAME = "serverhost"
                val PATTERN = Regex("[a-z]+")
                val NAMES = listOf("a", "b")
                val BY_NAME = mapOf("a" to Point(1))
                val JAVA_NAMES: List<String> = java.util.Collections.unmodifiableList(listOf("a"))
                val ORIGIN = Point(0)
                val dispatcher = Dispatchers.IO
                val computed: AtomicInteger get() = AtomicInteger()
                fun counter() = AtomicInteger()
            }

            object Names : List<String> by listOf("a"), Comparable<Names> {
                override fun compareTo(other: Names) = 0
            }

            enum class Level(val label: String, val names: List<String>) : Runnable {
                LOW("low", listOf("a"));

                override fun run() = Unit
            }

            class Service {
                val counter = AtomicInteger()
                val listener = object {
                    val calls = AtomicInteger()
                }

                fun run() {
                    val local = AtomicInteger()
                }
            }
        """.trimIndent()
        assertThat(lint(code)).isEmpty()
    }
}
