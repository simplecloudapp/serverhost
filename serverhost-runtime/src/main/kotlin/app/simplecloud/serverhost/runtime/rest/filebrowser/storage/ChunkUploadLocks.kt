package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * One lock per upload. The thread holding a lock retires it when its upload ends; a thread that was waiting for a
 * retired lock locks the current one of the upload instead.
 */
internal class ChunkUploadLocks {

    private val locks = ConcurrentHashMap<String, ReentrantLock>()

    /**
     * Waits for the lock of [uploadId] and returns it locked.
     */
    tailrec fun lock(uploadId: String): ReentrantLock {
        val lock = locks.computeIfAbsent(uploadId) { ReentrantLock() }
        lock.lock()
        if (locks[uploadId] === lock) {
            return lock
        }
        lock.unlock()
        return lock(uploadId)
    }

    /**
     * Returns the lock of [uploadId] locked, or `null` if the upload has no lock or another thread holds it.
     */
    fun tryLock(uploadId: String): ReentrantLock? {
        val lock = locks[uploadId] ?: return null
        if (!lock.tryLock()) {
            return null
        }
        if (locks[uploadId] === lock) {
            return lock
        }
        lock.unlock()
        return null
    }

    /**
     * Removes [lock] as the lock of [uploadId]; a newer lock of the upload stays. Only the thread holding [lock] may
     * call this.
     */
    fun retire(uploadId: String, lock: ReentrantLock) {
        locks.remove(uploadId, lock)
    }
}
