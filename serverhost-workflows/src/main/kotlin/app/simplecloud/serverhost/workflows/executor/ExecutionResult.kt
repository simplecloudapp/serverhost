package app.simplecloud.serverhost.workflows.executor

/**
 * Represents the result of an execution.
 * Contains information about whether the execution was successful, any error messages, and execution duration.
 */
data class ExecutionResult(
    val success: Boolean,
    val errorMessage: String? = null,
    val executionDurationMs: Long = 0,
) {

    /**
     * This result, with [durationMs] as its duration if the action didn't set one. A success without a duration
     * loses its error message, a failure without one gets "Unknown error".
     * @param durationMs The measured duration in milliseconds
     */
    internal fun withDurationIfUnset(durationMs: Long): ExecutionResult = when {
        executionDurationMs != 0L -> this
        success -> success(durationMs)
        else -> failure(errorMessage ?: "Unknown error", durationMs)
    }

    companion object {
        /**
         * Creates a successful execution result.
         * @param executionDurationMs The duration of the execution in milliseconds
         * @return A successful execution result
         */
        fun success(executionDurationMs: Long = 0): ExecutionResult {
            return ExecutionResult(true, null, executionDurationMs)
        }

        /**
         * Creates a failed execution result with the given error message.
         * @param errorMessage The error message
         * @param executionDurationMs The duration of the execution in milliseconds
         * @return A failed execution result
         */
        fun failure(errorMessage: String, executionDurationMs: Long = 0): ExecutionResult {
            return ExecutionResult(false, errorMessage, executionDurationMs)
        }
    }
}
