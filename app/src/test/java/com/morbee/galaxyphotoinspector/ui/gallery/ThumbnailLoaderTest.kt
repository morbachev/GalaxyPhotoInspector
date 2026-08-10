package com.morbee.galaxyphotoinspector.ui.gallery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ThumbnailLoaderTest {
    @Test
    fun securityExceptionIsClassifiedAsPermissionChange() = runTest {
        val result = loadThumbnailResult<String> { throw SecurityException("revoked") }

        assertEquals(ThumbnailLoadResult.PermissionChanged, result)
    }

    @Test
    fun individualThumbnailFailureDoesNotEscape() = runTest {
        val result = loadThumbnailResult<String> { error("decode failed") }

        assertEquals(ThumbnailLoadResult.Unavailable, result)
    }

    @Test
    fun cancellationExceptionIsRethrown() {
        assertThrows(CancellationException::class.java) {
            runTest {
                loadThumbnailResult<String> { throw CancellationException("cancelled") }
            }
        }
    }
}
