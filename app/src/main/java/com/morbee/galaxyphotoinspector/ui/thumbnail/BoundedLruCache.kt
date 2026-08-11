package com.morbee.galaxyphotoinspector.ui.thumbnail

/** A synchronized, strictly byte-bounded memory-only LRU. */
internal class BoundedLruCache<K : Any, V : Any>(
    val maximumWeight: Long,
    private val weigh: (V) -> Long,
) {
    private data class Entry<V>(val value: V, val weight: Long)

    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)
    var currentWeight: Long = 0L
        private set

    init {
        require(maximumWeight > 0L)
    }

    @Synchronized
    operator fun get(key: K): V? = entries[key]?.value

    @Synchronized
    fun put(key: K, value: V): Boolean {
        val weight = weigh(value)
        if (weight <= 0L || weight > maximumWeight) return false
        entries.remove(key)?.let { currentWeight -= it.weight }
        entries[key] = Entry(value, weight)
        currentWeight += weight
        trimToWeightLocked(maximumWeight)
        return true
    }

    @Synchronized
    fun trimToWeight(targetWeight: Long) {
        trimToWeightLocked(targetWeight.coerceIn(0L, maximumWeight))
    }

    @Synchronized
    fun clear() {
        entries.clear()
        currentWeight = 0L
    }

    @Synchronized
    fun size(): Int = entries.size

    private fun trimToWeightLocked(targetWeight: Long) {
        val iterator = entries.entries.iterator()
        while (currentWeight > targetWeight && iterator.hasNext()) {
            val entry = iterator.next().value
            currentWeight -= entry.weight
            iterator.remove()
        }
    }
}
