package com.morbee.galaxyphotoinspector.data.mediastore

import java.io.Closeable
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class MediaStorePhotoRepositoryTest {
    @Test
    fun nullQueryResultIsAnError() {
        assertThrows(MediaStoreQueryUnavailableException::class.java) {
            readAllRows<Int>(cursor = null)
        }
    }

    @Test
    fun cursorClosesAfterSuccessfulRead() {
        val cursor = FakeRowCursor(rowCount = 3)

        assertEquals(listOf(0, 1, 2), readAllRows(cursor))
        assertTrue(cursor.closed)
    }

    @Test
    fun cursorClosesWhenIterationThrows() {
        val cursor = FakeRowCursor(rowCount = 5, failAtMove = 2)

        assertThrows(IllegalStateException::class.java) {
            readAllRows(cursor)
        }
        assertTrue(cursor.closed)
    }

    @Test
    fun cursorClosesWhenCoroutineCancellationIsObserved() {
        val cursor = FakeRowCursor(rowCount = 100)
        var checks = 0

        assertThrows(CancellationException::class.java) {
            readAllRows(cursor) {
                checks++
                if (checks == 20) throw CancellationException("cancelled")
            }
        }

        assertTrue(cursor.closed)
        assertTrue(cursor.readCount < 100)
    }

    @Test
    fun fiftyThousandRowsAreReadWithoutAnUnboundedPreallocation() {
        val cursor = FakeRowCursor(rowCount = 50_000)

        val rows = readAllRows(cursor)

        assertEquals(50_000, rows.size)
        assertEquals(49_999, rows.last())
        assertTrue(cursor.closed)
    }

    private class FakeRowCursor(
        private val rowCount: Int,
        private val failAtMove: Int? = null,
    ) : RowCursor<Int>, Closeable {
        private var position = -1
        var closed = false
            private set
        var readCount = 0
            private set

        override val count: Int
            get() = rowCount

        override fun moveToNext(): Boolean {
            position++
            if (position == failAtMove) error("cursor failure")
            return position < rowCount
        }

        override fun readCurrent(): Int {
            readCount++
            return position
        }

        override fun close() {
            assertFalse(closed)
            closed = true
        }
    }
}
