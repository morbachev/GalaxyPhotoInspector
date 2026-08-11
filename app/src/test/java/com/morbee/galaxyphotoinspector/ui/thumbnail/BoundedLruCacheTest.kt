package com.morbee.galaxyphotoinspector.ui.thumbnail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedLruCacheTest {
    @Test
    fun leastRecentlyUsedEntryIsEvictedWithinStrictWeightBound() {
        val cache = BoundedLruCache<String, String>(maximumWeight = 6) { it.length.toLong() }
        cache.put("a", "aaa")
        cache.put("b", "bb")
        cache["a"]

        cache.put("c", "cc")

        assertNull(cache["b"])
        assertEquals("aaa", cache["a"])
        assertEquals("cc", cache["c"])
        assertTrue(cache.currentWeight <= cache.maximumWeight)
    }

    @Test
    fun valueLargerThanBoundIsNeverCached() {
        val cache = BoundedLruCache<String, String>(maximumWeight = 3) { it.length.toLong() }

        val stored = cache.put("huge", "1234")

        assertEquals(false, stored)
        assertEquals(0, cache.size())
        assertEquals(0L, cache.currentWeight)
    }
}
