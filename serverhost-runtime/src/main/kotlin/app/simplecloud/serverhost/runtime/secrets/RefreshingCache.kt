package app.simplecloud.serverhost.runtime.secrets

import org.apache.logging.log4j.LogManager
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * A value loaded from the controller and kept for [maxAge], so that the workflows of starting servers don't each ask
 * the controller. After a failed load it keeps the last value and loads again after [retryDelay]. [description] names
 * the value in the log.
 */
internal class RefreshingCache<T>(
    private val description: String,
    initialValue: T,
    private val maxAge: Duration,
    private val retryDelay: Duration,
    private val timeSource: TimeSource,
    private val load: () -> T,
) {
    private val logger = LogManager.getLogger(RefreshingCache::class.java)

    // Loading holds the lock, so concurrent callers wait for one load instead of each starting their own.
    private val lock = ReentrantLock()

    // Read and written only under the lock; an atomic because the style guide allows no var.
    private val cached = AtomicReference(CachedValue(initialValue, timeSource.markNow()))

    fun get(): T = lock.withLock {
        val current = cached.get()
        val due = current.refreshAt.hasPassedNow()
        when {
            due -> refresh(current.value)
            else -> current.value
        }
    }

    /** Makes the next [get] load the value again. */
    fun invalidate() = lock.withLock {
        val current = cached.get()
        cached.set(CachedValue(current.value, timeSource.markNow()))
    }

    @Suppress("TooGenericExceptionCaught") // whatever fails, the last value is kept until the next try
    private fun refresh(lastValue: T): T {
        val refreshed = try {
            val value = load()
            CachedValue(value, timeSource.markNow() + maxAge)
        } catch (error: Exception) {
            logger.warn("Failed to refresh {}; trying again in {}: {}", description, retryDelay, error.message)
            CachedValue(lastValue, timeSource.markNow() + retryDelay)
        }
        cached.set(refreshed)
        return refreshed.value
    }

    private data class CachedValue<T>(
        val value: T,
        val refreshAt: TimeMark,
    )
}
