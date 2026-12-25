package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.shared.http.GuardedHttpClient
import app.simplecloud.serverhost.shared.http.HttpPolicy
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import app.simplecloud.serverhost.workflows.executor.readVariable
import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import com.sun.net.httpserver.HttpServer
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class UploadActionTest {

    @TempDir
    lateinit var tempDir: Path

    private val requests = CopyOnWriteArrayList<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    @BeforeEach
    fun startServer() {
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            val authorization = exchange.requestHeaders.getFirst("Authorization")
            requests.add("${exchange.requestMethod} ${exchange.requestURI.path} $authorization $body")
            val status = when (exchange.requestURI.path) {
                "/fail" -> 500
                else -> 200
            }
            val response = when (exchange.requestURI.path) {
                "/large" -> "x".repeat(LARGE_RESPONSE_BYTES)
                else -> "stored"
            }.toByteArray()
            exchange.sendResponseHeaders(status, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
    }

    @AfterEach
    fun stopServer() {
        server.stop(0)
    }

    @Test
    fun `uploads a file with PUT and stores the response`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")
        val context = context()

        val result = upload(context) {
            it.node("from").set(file.toString())
            it.node("to").set("${baseUrl()}/upload")
        }

        assertEquals(ExecutionResult.success(), result)
        assertEquals(listOf("PUT /upload null content"), requests)
        assertEquals("200", context.readVariable("upload.response.code"))
        assertEquals("stored", context.readVariable("upload.response.body"))
    }

    @Test
    fun `a workflow template reads the response code`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")
        val context = context()

        upload(context) {
            it.node("from").set(file.toString())
            it.node("to").set("${baseUrl()}/upload")
        }
        val translated = ConfigurationUtils.translateString("{{ vars.upload.response.code }}", context.getContextNode())

        assertEquals("200", translated)
    }

    @Test
    fun `a secret in the upload URL is neither logged nor in the failure message`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")
        val runtime = BasicConfigurationNode.root().also { it.node("url").set("${baseUrl()}/fail?token=$SECRET") }

        val (result, messages) = captureLog {
            upload(context(runtime)) {
                it.node("from").set(file.toString())
                it.node("to").set("{{ runtime.url }}")
            }
        }

        assertEquals(false, result.success)
        assertFalse(SECRET in result.errorMessage.orEmpty(), result.errorMessage)
        assertContains(messages.joinToString("\n"), "127.0.0.1")
        assertFalse(messages.any { message -> SECRET in message }, messages.toString())
    }

    @Test
    fun `a failed request names the URL without its query`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")
        val closedPort = ServerSocket(0).use { socket -> socket.localPort }

        val (result, messages) = captureLog {
            upload(context()) {
                it.node("from").set(file.toString())
                it.node("to").set("http://127.0.0.1:$closedPort/upload?token=$SECRET")
            }
        }

        assertContains(result.errorMessage.orEmpty(), "127.0.0.1:$closedPort/...")
        assertFalse(SECRET in result.errorMessage.orEmpty(), result.errorMessage)
        assertFalse(messages.any { message -> SECRET in message }, messages.toString())
    }

    @Test
    fun `an invalid upload URL is reported as written in the workflow`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")
        val runtime = BasicConfigurationNode.root().also { it.node("url").set("not a url?token=$SECRET") }

        val result = upload(context(runtime)) {
            it.node("from").set(file.toString())
            it.node("to").set("{{ runtime.url }}")
        }

        assertEquals(ExecutionResult.failure("Invalid upload URL: {{ runtime.url }}"), result)
    }

    @Test
    fun `uses the configured method and a translated bearer token`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")
        val runtime = BasicConfigurationNode.root().also { it.node("token").set("secret") }

        val result = upload(context(runtime)) {
            it.node("from").set(file.toString())
            it.node("to").set("${baseUrl()}/upload")
            it.node("method").set("post")
            it.node("authorization-bearer").set("{{ runtime.token }}")
        }

        assertEquals(ExecutionResult.success(), result)
        assertEquals(listOf("POST /upload Bearer secret content"), requests)
    }

    @Test
    fun `a blank bearer token sends no authorization`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")

        upload(context()) {
            it.node("from").set(file.toString())
            it.node("to").set("${baseUrl()}/upload")
            it.node("authorization-bearer").set(" ")
        }

        assertEquals(listOf("PUT /upload null content"), requests)
    }

    @Test
    fun `an unsuccessful response fails the upload`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")
        val context = context()

        val result = upload(context) {
            it.node("from").set(file.toString())
            it.node("to").set("${baseUrl()}/fail")
        }

        assertEquals("500", context.readVariable("upload.response.code"))
        assertEquals("stored", context.readVariable("upload.response.body"))
        assertEquals(false, result.success)
        assertEquals(true, result.errorMessage?.startsWith("Upload failed 500"))
    }

    @Test
    fun `a missing file fails without a request`() {
        val missing = tempDir.resolve("missing.txt")

        val result = upload(context()) {
            it.node("from").set(missing.toString())
            it.node("to").set("${baseUrl()}/upload")
        }

        assertEquals(ExecutionResult.failure("File does not exist: $missing"), result)
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `a directory cannot be uploaded`() {
        val result = upload(context()) {
            it.node("from").set(tempDir.toString())
            it.node("to").set("${baseUrl()}/upload")
        }

        assertEquals(ExecutionResult.failure("Upload source must be a file, not a directory: $tempDir"), result)
    }

    @Test
    fun `missing parameters fail`() {
        val noSource = upload(context()) { it.node("to").set("${baseUrl()}/upload") }
        val noTarget = upload(context()) { it.node("from").set("file") }

        assertEquals(ExecutionResult.failure("Missing required parameter: from"), noSource)
        assertEquals(ExecutionResult.failure("Missing required parameter: to"), noTarget)
        assertNull(context().readVariable("upload.response.code"))
    }

    @Test
    fun `keeps only a short excerpt of the response`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")
        val context = context()

        val result = upload(context) {
            it.node("from").set(file.toString())
            it.node("to").set("${baseUrl()}/large")
        }

        assertEquals(ExecutionResult.success(), result)
        assertEquals(64 * 1024, context.readVariable("upload.response.body").orEmpty().length)
    }

    @Test
    fun `refuses uploads to private addresses unless the host is trusted`() {
        val file = Files.writeString(tempDir.resolve("backup.txt"), "content")
        val untrusted = UploadAction(GuardedHttpClient(HttpPolicy(trustedHosts = emptySet())))

        for (scheme in listOf("http", "https")) {
            val result = upload(context(), untrusted) {
                it.node("from").set(file.toString())
                it.node("to").set("$scheme://127.0.0.1:${server.address.port}/upload")
            }

            assertEquals(false, result.success, scheme)
            assertContains(result.errorMessage.orEmpty(), "TRUSTED_HTTP_HOSTS", message = scheme)
        }
        assertEquals(emptyList(), requests)
    }

    private fun baseUrl() = "http://127.0.0.1:${server.address.port}"

    // Runs [block] and returns its result with the messages UploadAction logged meanwhile, those of the exceptions it
    // logged included.
    private fun <T> captureLog(block: () -> T): Pair<T, List<String>> {
        val logger = LogManager.getLogger(UploadAction::class.java) as Logger
        val appender = CapturingAppender()
        appender.start()
        logger.addAppender(appender)
        try {
            return block() to appender.messages.toList()
        } finally {
            logger.removeAppender(appender)
            appender.stop()
        }
    }

    private class CapturingAppender : AbstractAppender("capturing", null, null, true, Property.EMPTY_ARRAY) {
        val messages = CopyOnWriteArrayList<String>()

        override fun append(event: LogEvent) {
            messages.add(event.message.formattedMessage)
            val thrown = event.thrown
            if (thrown != null) {
                messages.add(thrown.toString())
            }
        }
    }

    private fun upload(
        context: WorkflowContext,
        action: UploadAction = UploadAction(GuardedHttpClient(HttpPolicy(trustedHosts = setOf("127.0.0.1")))),
        configure: (ConfigurationNode) -> Unit,
    ): ExecutionResult {
        val parameters = BasicConfigurationNode.root().also(configure)
        val step = WorkflowStepConfig(name = "upload", uses = "simplecloud/upload", with = parameters)
        return action.execute(step, parameters, context)
    }

    private fun context(runtime: ConfigurationNode = BasicConfigurationNode.root()) =
        WorkflowContext(
            WorkflowExecutor(emptyList()),
            WorkflowConfig(name = "upload"),
            runtime,
        )

    private companion object {
        const val LARGE_RESPONSE_BYTES = 100 * 1024
        const val SECRET = "s3cr3t-token"
    }
}
