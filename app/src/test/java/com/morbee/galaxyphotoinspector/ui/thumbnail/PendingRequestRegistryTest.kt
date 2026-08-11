package com.morbee.galaxyphotoinspector.ui.thumbnail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingRequestRegistryTest {
    @Test
    fun closeCancelsPendingClearsRegistryAndIsIdempotent() {
        val cancelled = mutableListOf<Int>()
        val registry = PendingRequestRegistry<Int>(cancelled::add)

        assertTrue(registry.register(1))
        assertTrue(registry.register(2))
        registry.unregister(1)
        registry.close()
        registry.close()

        assertEquals(listOf(2), cancelled)
        assertEquals(0, registry.pendingCount())
        assertFalse(registry.register(3))
        assertEquals(listOf(2, 3), cancelled)
    }
}
