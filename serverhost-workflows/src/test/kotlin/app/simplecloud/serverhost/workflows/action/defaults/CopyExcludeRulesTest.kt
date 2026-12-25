package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

class CopyExcludeRulesTest {

    private val context = WorkflowContext(
        WorkflowExecutor(emptyList()),
        WorkflowConfig(name = "exclude-test"),
        BasicConfigurationNode.root(),
    )

    @Test
    fun `an exclude value that is neither a list nor an expression resolves to no rules without a log line`() {
        val exclude = BasicConfigurationNode.root().also { node -> node.node("path").set("logs") }

        val (rules, messages) = resolveLogged(exclude)

        assertEquals(0, rules.size)
        assertEquals(emptyList(), messages)
    }

    @Test
    fun `resolved exclude patterns are logged`() {
        val exclude = BasicConfigurationNode.root().setList(String::class.java, listOf("logs", "plugins/*.jar"))

        val (rules, messages) = resolveLogged(exclude)

        assertEquals(2, rules.size)
        assertEquals(listOf("Resolved exclude patterns: [logs, plugins/*.jar]"), messages)
    }

    private fun resolveLogged(exclude: ConfigurationNode): Pair<CopyExcludeRules, List<String>> {
        val logger = LogManager.getLogger(CopyExcludeRules::class.java) as Logger
        val appender = CapturingAppender()
        appender.start()
        logger.addAppender(appender)
        try {
            return CopyExcludeRules.resolve(exclude, context) to appender.messages.toList()
        } finally {
            logger.removeAppender(appender)
            appender.stop()
        }
    }

    private class CapturingAppender : AbstractAppender("capturing", null, null, true, Property.EMPTY_ARRAY) {
        val messages = CopyOnWriteArrayList<String>()

        override fun append(event: LogEvent) {
            messages.add(event.message.formattedMessage)
        }
    }
}
