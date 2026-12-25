package app.simplecloud.serverhost.workflows.executor

import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.util.ConfigurationPaths
import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkflowContextTest {

    private lateinit var workflowExecutor: WorkflowExecutor
    private lateinit var workflowConfig: WorkflowConfig
    private lateinit var runtimeConfig: ConfigurationNode
    private lateinit var context: WorkflowContext

    @BeforeEach
    fun setUp() {
        workflowExecutor = WorkflowExecutor(emptyList())

        val variablesNode = BasicConfigurationNode.root()
        variablesNode.node("greeting").set("Hello")
        variablesNode.node("target").set("World")

        workflowConfig = WorkflowConfig(
            name = "test-workflow",
            variables = variablesNode,
            steps = listOf(
                WorkflowStepConfig(
                    name = "step1",
                    uses = "test",
                ),
                WorkflowStepConfig(
                    name = "step2",
                    uses = "test",
                ),
            ),
        )

        runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("environment").set("test")
        runtimeConfig.node("debug").set(true)

        context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)
    }

    @Test
    fun `a variable that is set is read by templates`() {
        context.setVariable("testVar", "testValue")

        val translated = ConfigurationUtils.translateString("{{ vars.testVar }}", context.getContextNode())

        assertEquals("testValue", translated)
    }

    @Test
    fun `a dotted variable name is set as nested nodes that templates read`() {
        context.setVariable("upload.response.code", "200")

        val translated = ConfigurationUtils.translateString("{{ vars.upload.response.code }}", context.getContextNode())

        assertEquals("200", translated)
    }

    @Test
    fun `the runtime configuration is the one the context was created with`() {
        val environment = context.withRuntimeConfig { runtimeConfig -> runtimeConfig.node("environment").string }
        val debug = context.withRuntimeConfig { runtimeConfig -> runtimeConfig.node("debug").getBoolean() }

        assertEquals("test", environment)
        assertEquals(true, debug)
    }

    @Test
    fun `an async step's result is read by the step name`() {
        val result = ExecutionResult.failure("Test failure")

        context.executionRecord.setAsyncStepResult("testStep", result)

        assertEquals(result, context.executionRecord.getAsyncStepResult("testStep"))
        assertNull(context.executionRecord.getAsyncStepResult("other"))
    }

    @Test
    fun `the context node holds the variables under vars and the runtime configuration under runtime`() {
        val contextNode = context.getContextNode()

        assertEquals("Hello", contextNode.node("vars").node("greeting").string)
        assertEquals("World", contextNode.node("vars").node("target").string)
        assertEquals("test", contextNode.node("runtime").node("environment").string)
        assertEquals(true, contextNode.node("runtime").node("debug").getBoolean())
    }

    @Test
    fun `variables can reference other variables`() {
        val variablesNode = BasicConfigurationNode.root()
        variablesNode.node("greeting").set("Hello")
        variablesNode.node("target").set("{{ vars.greeting }} World")

        val config = WorkflowConfig(
            name = "translation-test",
            variables = variablesNode,
        )

        val translationContext = WorkflowContext(workflowExecutor, config)

        assertEquals("Hello", translationContext.readVariable("greeting"))
        assertEquals("Hello World", translationContext.readVariable("target"))
    }

    @Test
    fun `the time variables are in the context node`() {
        val fixedInstant = Instant.parse("2026-03-18T10:15:30Z")
        val fixedClock = Clock.fixed(fixedInstant, ZoneId.of("Europe/Berlin"))

        val fixedContext = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig, fixedClock)
        val contextNode = fixedContext.getContextNode()

        assertEquals("Europe/Berlin", contextNode.node("time", "zoneId").string)
        assertEquals("2026-03-18T11:15:30+01:00", contextNode.node("time", "now", "iso").string)
        assertEquals("2026-03-18", contextNode.node("time", "now", "date").string)
        assertEquals("11:15:30", contextNode.node("time", "now", "time").string)
        assertEquals(fixedInstant.toEpochMilli(), contextNode.node("time", "now", "epochMillis").long)
        assertEquals("2026-03-18T10:15:30Z", contextNode.node("time", "utc", "iso").string)
    }

    @Test
    fun `variables can reference the time variables`() {
        val fixedClock = Clock.fixed(
            Instant.parse("2026-03-18T10:15:30Z"),
            ZoneId.of("Europe/Berlin"),
        )
        val variablesNode = BasicConfigurationNode.root()
        variablesNode.node("runDate").set("{{ time.now.date }}")
        variablesNode.node("runHour").set("{{ time.now.hour }}")
        variablesNode.node("fileName").set("backup-{{ time.now.date }}-{{ time.now.hour }}{{ time.now.minute }}")

        val config = WorkflowConfig(
            name = "time-translation-test",
            variables = variablesNode,
        )

        val translationContext = WorkflowContext(
            workflowExecutor,
            config,
            BasicConfigurationNode.root(),
            fixedClock,
        )
        assertEquals("2026-03-18", translationContext.readVariable("runDate"))
        assertEquals("11", translationContext.readVariable("runHour"))
        assertEquals("backup-2026-03-18-1115", translationContext.readVariable("fileName"))
    }

    @Test
    fun `the workflow store is kept in the runtime configuration`() {
        context.withWorkflowStore { store ->
            ConfigurationPaths.nodeAt(store, "plugins.downloaded-paths")
                .setList(String::class.java, listOf("/tmp/a.jar", "/tmp/b.jar"))
        }

        val runtimeValues = context.withRuntimeConfig { runtimeConfig ->
            runtimeConfig.node("workflow-store", "plugins", "downloaded-paths").getList(String::class.java).orEmpty()
        }
        assertEquals(listOf("/tmp/a.jar", "/tmp/b.jar"), runtimeValues)

        val translated = ConfigurationUtils.translateString(
            "{{ runtime.workflow-store.plugins.downloaded-paths }}",
            context.getContextNode(),
        )
        assertTrue(translated.contains("/tmp/a.jar"))
        assertTrue(translated.contains("/tmp/b.jar"))
    }

    @Test
    fun `context sections are in the context node but not in the runtime configuration`() {
        val secretsNode = BasicConfigurationNode.root()
        secretsNode.node("DATABASE_PASSWORD").set("hunter2")
        context.setContextSection("secrets", secretsNode)

        val contextNode = context.getContextNode()

        assertEquals("hunter2", contextNode.node("secrets", "DATABASE_PASSWORD").string)
        assertEquals(
            "password=hunter2",
            ConfigurationUtils.translateString(
                "password={{ secrets.DATABASE_PASSWORD }}",
                contextNode,
            ),
        )
        assertTrue(runtimeConfig.node("secrets").isNull)
    }

    @Test
    fun `the store returns values by key and a default for missing keys`() {
        val plugins = arrayOf("a", "b")
        context.set("number", 5)
        context.set("plugins", plugins)

        val number: Int? = context.get("number")
        val storedPlugins: Array<String>? = context.get("plugins")
        val missing: String? = context.get("missing")

        assertEquals(5, number)
        assertTrue(storedPlugins.contentEquals(plugins))
        assertEquals(null, missing)
    }

    @Test
    fun `the store returns null for a value of another type`() {
        context.set("number", 5)

        val text: String? = context.get("number")
        val number: Number? = context.get("number")

        assertNull(text)
        assertNull(context.get("number", String::class.java))
        assertEquals(5, number)
    }

    @Test
    fun `the workflow store is its node in the runtime configuration`() {
        val store = context.withWorkflowStore { store -> store }

        assertEquals(runtimeConfig.node("workflow-store"), store)
    }

    @Test
    fun `the context node is copied while the workflow store is locked`() {
        val copied = AtomicReference<ConfigurationNode>()
        val reader = Thread { copied.set(context.getContextNode()) }

        context.withWorkflowStore { store ->
            reader.start()
            reader.join(LOCK_WAIT_MS)
            store.node("written").set("inside the lock")
        }
        reader.join()

        assertEquals("inside the lock", copied.get().node("runtime", "workflow-store", "written").string)
    }

    @Test
    fun `an async step's result can be replaced`() {
        context.executionRecord.setAsyncStepResult("first", ExecutionResult.success(1))
        context.executionRecord.setAsyncStepResult("first", ExecutionResult.failure("again", 3))

        assertEquals(ExecutionResult.failure("again", 3), context.executionRecord.getAsyncStepResult("first"))
    }

    private companion object {
        const val LOCK_WAIT_MS = 200L
    }
}
