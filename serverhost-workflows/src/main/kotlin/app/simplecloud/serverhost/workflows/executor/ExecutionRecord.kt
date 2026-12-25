package app.simplecloud.serverhost.workflows.executor

import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The results and the jobs of a workflow's async steps, by step name. It exists so that the executor can keep this
 * bookkeeping in the context, where async steps record their result, apart from what actions read. Async steps record
 * at the same time, so both are thread-safe. The results of the other steps are only returned, not kept.
 */
internal class ExecutionRecord {

    private val stepResults = ConcurrentHashMap<String, ExecutionResult>()
    private val asyncJobs = CopyOnWriteArrayList<Job>()

    /** Records the result of the async step named [stepName]; a later result for the same name replaces it. */
    fun setAsyncStepResult(stepName: String, result: ExecutionResult) {
        stepResults[stepName] = result
    }

    /** The result recorded for the async step named [stepName], or null if none is. */
    fun getAsyncStepResult(stepName: String): ExecutionResult? = stepResults[stepName]

    fun addAsyncJob(job: Job) {
        asyncJobs.add(job)
    }

    fun asyncJobCount(): Int = asyncJobs.size

    /** Blocks until all async jobs are complete. */
    fun awaitAsyncJobs() {
        runBlocking {
            asyncJobs.joinAll()
        }
    }
}
