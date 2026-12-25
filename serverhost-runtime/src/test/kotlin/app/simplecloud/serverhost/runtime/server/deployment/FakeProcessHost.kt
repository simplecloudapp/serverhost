package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.Platform
import app.simplecloud.serverhost.runtime.process.ProcessHost
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.process.RunningProcess
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * A host whose process is controlled by the test. [start] can be held open with [holdStart] and made to fail with
 * [failure]; [recover] runs [beforeRecover] first, which may check the state during recovery or throw, and returns
 * the process registered for the ref in [recoverable], or [process].
 */
class FakeProcessHost(
    override val type: DeploymentType = DeploymentType.LOCAL,
) : ProcessHost {

    override val platform = Platform.detectCurrent()

    val process = FakeProcess()
    val startedSpec = AtomicReference<LaunchSpec?>(null)
    val failure = AtomicReference<Exception?>(null)
    val beforeRecover = AtomicReference<() -> Unit> {}
    val recoverable = ConcurrentHashMap<ProcessRef, FakeProcess>()

    private val startEntered = CountDownLatch(1)
    private val startGate = AtomicReference(CountDownLatch(0))

    override fun start(spec: LaunchSpec): RunningProcess {
        startedSpec.set(spec)
        startEntered.countDown()
        startGate.get().await(10, TimeUnit.SECONDS)
        when (val exception = failure.get()) {
            null -> Unit
            else -> throw exception
        }
        return process
    }

    override fun recover(name: String, ref: ProcessRef): RunningProcess {
        beforeRecover.get().invoke()
        return recoverable.getOrDefault(ref, process)
    }

    fun holdStart() = startGate.set(CountDownLatch(1))

    fun awaitStart() = check(startEntered.await(10, TimeUnit.SECONDS)) { "start was not called" }

    fun releaseStart() = startGate.get().countDown()

    class FakeProcess(
        override val ref: ProcessRef = ProcessRef("4242", 1_700_000_000_000),
    ) : RunningProcess {
        override val exit = CompletableFuture<Int?>()
        val stops = AtomicInteger()
        val removes = AtomicInteger()
        val alive = AtomicReference(true)
        val exitsOnStop = AtomicReference(true)
        val stopFailure = AtomicReference<Exception?>(null)

        // A running process exits when asked to stop, unless the test completes [exit] itself later.
        override fun stop(): Boolean {
            stops.incrementAndGet()
            when (val exception = stopFailure.get()) {
                null -> Unit
                else -> throw exception
            }
            if (alive.get() && exitsOnStop.get()) exit.complete(null)
            return alive.get()
        }

        override fun remove() {
            removes.incrementAndGet()
        }
    }
}
