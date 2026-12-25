package app.simplecloud.serverhost.workflows.executor

/**
 * Represents the result of a workflow execution.
 * Contains the execution context, the execution result, and timing information.
 */
data class WorkflowExecutionResult(
    val context: WorkflowContext,
    val result: ExecutionResult,
    val startTimeMs: Long,
    val endTimeMs: Long,
) {
    /**
     * Gets the total duration of the workflow execution in milliseconds.
     * @return The duration in milliseconds
     */
    val durationMs: Long
        get() = endTimeMs - startTimeMs
}
