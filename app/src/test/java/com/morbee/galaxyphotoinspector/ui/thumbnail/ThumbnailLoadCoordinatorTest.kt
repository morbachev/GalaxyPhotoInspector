package com.morbee.galaxyphotoinspector.ui.thumbnail

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThumbnailLoadCoordinatorTest {
    @Test
    fun successfulLoadIsCachedAndSecondRequestIsCacheHit() = runTest {
        var sourceLoads = 0
        val coordinator = coordinator { request ->
            sourceLoads++
            ThumbnailSourceResult.Loaded("bitmap-${request.identity.documentId}")
        }

        val first = coordinator.load(request("one")) as ThumbnailResult.Ready
        val second = coordinator.load(request("one")) as ThumbnailResult.Ready

        assertFalse(first.fromMemoryCache)
        assertTrue(second.fromMemoryCache)
        assertEquals(first.value, second.value)
        assertEquals(1, sourceLoads)
    }

    @Test
    fun sourceFailureAndUnsupportedImageDoNotEnterCache() = runTest {
        var sourceLoads = 0
        val coordinator = coordinator {
            sourceLoads++
            ThumbnailSourceResult.Failed(ThumbnailFailureReason.UNSUPPORTED)
        }

        repeat(2) {
            assertEquals(
                ThumbnailResult.Failed(ThumbnailFailureReason.UNSUPPORTED),
                coordinator.load(request("unsupported")),
            )
        }
        assertEquals(2, sourceLoads)
    }

    @Test
    fun staleSourceFailsClosedAndIsNotCached() = runTest {
        var sourceLoads = 0
        val coordinator = coordinator {
            sourceLoads++
            ThumbnailSourceResult.Failed(ThumbnailFailureReason.STALE_SOURCE)
        }

        assertEquals(
            ThumbnailResult.Failed(ThumbnailFailureReason.STALE_SOURCE),
            coordinator.load(request("stale")),
        )
        assertEquals(
            ThumbnailResult.Failed(ThumbnailFailureReason.STALE_SOURCE),
            coordinator.load(request("stale")),
        )
        assertEquals(2, sourceLoads)
    }

    @Test
    fun cancellationAndRapidScrollNeverCacheIncompleteLoads() = runTest {
        val started = AtomicInteger()
        val cache = BoundedLruCache<ThumbnailCacheKey, String>(100) { it.length.toLong() }
        val coordinator = ThumbnailLoadCoordinator(
            source = ThumbnailSource {
                started.incrementAndGet()
                awaitCancellation()
            },
            cache = cache,
        )

        val jobs = List(40) { index ->
            launch { coordinator.load(request("scroll-$index")) }
        }
        runCurrent()
        jobs.forEach { it.cancelAndJoin() }

        assertEquals(40, started.get())
        assertEquals(0, cache.size())
    }

    @Test
    fun identityChangeAndExplicitClearInvalidateMemoryEntry() = runTest {
        var sourceLoads = 0
        val coordinator = coordinator {
            sourceLoads++
            ThumbnailSourceResult.Loaded("bitmap-$sourceLoads")
        }

        coordinator.load(request("same", lastModified = 1L))
        coordinator.load(request("same", lastModified = 2L))
        coordinator.clearMemory()
        coordinator.load(request("same", lastModified = 2L))

        assertEquals(3, sourceLoads)
    }

    @Test
    fun hugeGridPreviewAndZoomRequestsAreBoundedBeforeSourceLoad() = runTest {
        val observed = mutableListOf<ThumbnailPixelSize>()
        val coordinator = coordinator { request ->
            observed += request.requestedSize
            ThumbnailSourceResult.Loaded("ok")
        }

        coordinator.load(request("grid", ThumbnailPurpose.GRID, 20_000))
        coordinator.load(request("preview", ThumbnailPurpose.PREVIEW, 20_000))
        coordinator.load(request("zoom", ThumbnailPurpose.ZOOM, 20_000))

        assertEquals(ThumbnailPixelSize(384, 384), observed[0])
        assertEquals(ThumbnailPixelSize(1_600, 1_600), observed[1])
        assertEquals(ThumbnailPixelSize(3_072, 3_072), observed[2])
        assertEquals(88L * 1_024L * 1_024L, TOTAL_IMAGE_MEMORY_BUDGET_BYTES)
    }

    @Test
    fun tenThousandMetadataRowsDoNotStartEagerThumbnailLoads() = runTest {
        var sourceLoads = 0
        val coordinator = coordinator {
            sourceLoads++
            delay(1)
            ThumbnailSourceResult.Loaded("ok-${it.identity.documentId}")
        }
        val requests = List(10_000) { request("photo-$it") }

        assertEquals(0, sourceLoads)
        requests.take(8).forEach { coordinator.load(it) }

        assertEquals(8, sourceLoads)
    }

    private fun coordinator(
        source: suspend (PhotoThumbnailRequest) -> ThumbnailSourceResult<String>,
    ): ThumbnailLoadCoordinator<String> = ThumbnailLoadCoordinator(
        source = ThumbnailSource { source(it) },
        cache = BoundedLruCache(1_024) { it.length.toLong() },
    )

    private fun request(
        id: String,
        purpose: ThumbnailPurpose = ThumbnailPurpose.GRID,
        side: Int = 200,
        lastModified: Long = 1L,
    ) = PhotoThumbnailRequest(
        identity = PhotoThumbnailIdentity(
            selectedTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADCIM",
            selectedTreeDocumentId = "primary:DCIM",
            documentId = "primary:DCIM/$id.jpg",
            documentUri = "content://com.android.externalstorage.documents/tree/primary%3ADCIM/document/primary%3ADCIM%2F$id.jpg",
            sizeBytes = 10L,
            lastModifiedMillis = lastModified,
            mimeType = "image/jpeg",
        ),
        purpose = purpose,
        requestedSize = ThumbnailPixelSize(side, side),
    )
}
