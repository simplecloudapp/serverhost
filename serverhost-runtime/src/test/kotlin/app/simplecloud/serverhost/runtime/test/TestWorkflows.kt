package app.simplecloud.serverhost.runtime.test

import app.simplecloud.serverhost.workflows.ContextSectionSource
import app.simplecloud.serverhost.workflows.Workflows
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.repository.WorkflowRepository
import kotlinx.coroutines.CoroutineScope
import java.nio.file.Paths
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Workflows for tests. Their repository is never loaded, so lookups by workflow id find nothing, and it opens no watch
 * service and never uses its scope.
 */
fun testWorkflows(
    actions: List<WorkflowAction> = emptyList(),
    contextSections: Map<String, ContextSectionSource> = emptyMap(),
): Workflows = Workflows(
    WorkflowRepository(Paths.get("workflows"), CoroutineScope(EmptyCoroutineContext)),
    actions,
    contextSections,
)
