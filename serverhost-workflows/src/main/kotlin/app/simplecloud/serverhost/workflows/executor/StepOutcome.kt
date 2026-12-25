package app.simplecloud.serverhost.workflows.executor

/**
 * The result of a step, labelled for the workflow result, for example `Step '1. copy'`. It exists so that the executor
 * can combine the results of a workflow's steps into the workflow result with [combine].
 */
internal data class StepOutcome(val label: String, val result: ExecutionResult) {

    companion object {

        /**
         * The workflow result: it fails with the last failure, and succeeds with the sum of all durations if there is
         * none.
         */
        fun combine(outcomes: List<StepOutcome>): ExecutionResult {
            val lastFailureIndex = outcomes.indexOfLast { outcome -> !outcome.result.success }
            return when (lastFailureIndex) {
                -1 -> ExecutionResult.success(sumOfDurations(outcomes))
                else -> failureAt(outcomes, lastFailureIndex)
            }
        }

        /**
         * The failure of the outcome at [failureIndex]. Its duration counts the outcomes up to and including that
         * failure: the outcomes of async steps come after those of all steps, so a failed async step counts all of
         * them.
         */
        private fun failureAt(outcomes: List<StepOutcome>, failureIndex: Int): ExecutionResult {
            val failure = outcomes[failureIndex]
            val outcomesUpToFailure = outcomes.take(failureIndex + 1)
            val durationMs = sumOfDurations(outcomesUpToFailure)
            return ExecutionResult.failure("${failure.label} failed: ${failure.result.errorMessage}", durationMs)
        }

        private fun sumOfDurations(outcomes: List<StepOutcome>): Long {
            return outcomes.sumOf { outcome -> outcome.result.executionDurationMs }
        }
    }
}
