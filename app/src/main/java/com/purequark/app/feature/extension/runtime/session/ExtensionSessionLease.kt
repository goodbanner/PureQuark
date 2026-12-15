package com.purequark.app.feature.extension.runtime.session

/** Only one manual backend may write an extension's snapshot at a time. */
internal object ExtensionSessionLease {
    private data class Entry(val owner: Any, var closing: Boolean = false)
    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val changed = lock.newCondition()
    private val owners = mutableMapOf<String, Entry>()
    /** Waiting is allowed only on the setup worker, and only for an owner already closing. */
    fun acquire(id: String, owner: Any, waitForClosing: Boolean = false): Boolean = locked {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(6)
        while (owners.containsKey(id)) {
            if (!waitForClosing || owners[id]?.closing != true) return@locked false
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) return@locked false
            changed.awaitNanos(remaining)
        }
        owners[id] = Entry(owner)
        true
    }
    fun closing(id: String, owner: Any) = locked {
        owners[id]?.takeIf { it.owner === owner }?.closing = true
    }
    fun release(id: String, owner: Any) = locked {
        if (owners[id]?.owner === owner) { owners.remove(id); changed.signalAll() }
    }
    private inline fun <T> locked(action: () -> T): T {
        lock.lock()
        try { return action() } finally { lock.unlock() }
    }
}
