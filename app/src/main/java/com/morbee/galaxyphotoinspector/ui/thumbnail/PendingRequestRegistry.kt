package com.morbee.galaxyphotoinspector.ui.thumbnail

/** Thread-safe, idempotently closeable registry used to cancel lifecycle-bound platform work. */
internal class PendingRequestRegistry<T>(
    private val cancel: (T) -> Unit,
) {
    private val lock = Any()
    private val requests = LinkedHashSet<T>()
    private var closed = false

    fun register(request: T): Boolean = synchronized(lock) {
        if (closed) {
            cancel(request)
            false
        } else {
            requests += request
            true
        }
    }

    fun unregister(request: T) = synchronized(lock) {
        requests.remove(request)
        Unit
    }

    fun close() {
        val pending = synchronized(lock) {
            if (closed) return
            closed = true
            requests.toList().also { requests.clear() }
        }
        pending.forEach(cancel)
    }

    internal fun pendingCount(): Int = synchronized(lock) { requests.size }
}
