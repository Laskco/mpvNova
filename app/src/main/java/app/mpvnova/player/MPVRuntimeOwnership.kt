package app.mpvnova.player

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** Coordinates access to libmpv, which exposes one process-wide native handle. */
internal object MPVRuntimeOwnership {
    private val runtimeLock = ReentrantReadWriteLock()
    @Volatile
    private var owner: Any? = null

    fun tryAcquire(candidate: Any): Boolean = runtimeLock.write {
        if (owner != null) return false
        owner = candidate
        true
    }

    fun release(candidate: Any) = runtimeLock.write {
        if (owner === candidate) {
            owner = null
        }
    }

    fun destroyAndRelease(candidate: Any, destroyNative: () -> Unit) = runtimeLock.write {
        try {
            destroyNative()
        } finally {
            if (owner === candidate) {
                owner = null
            }
        }
    }

    fun <T> withActiveRuntimeReadLock(block: () -> T): T? = runtimeLock.read {
        if (owner == null) null else block()
    }

    fun isOwnedBy(candidate: Any): Boolean = owner === candidate

    fun hasOwner(): Boolean = owner != null
}
