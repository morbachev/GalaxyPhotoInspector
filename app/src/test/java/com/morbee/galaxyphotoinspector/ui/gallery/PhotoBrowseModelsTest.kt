package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PhotoBrowseModelsTest {
    @Test
    fun everySortUsesStableDocumentIdentityTieBreak() {
        val b = photo("b", size = 20, captured = "2025:01:01 00:00:00", width = 4, height = 5)
        val a = photo("a", size = 20, captured = "2025:01:01 00:00:00", width = 4, height = 5)

        PhotoSort.entries.forEach { sort ->
            assertEquals(
                "$sort",
                listOf("a", "b"),
                browsePhotos(listOf(b, a), PhotoBrowseQuery(sort)).map { it.documentId },
            )
        }
    }

    @Test
    fun newestOldestLargestSmallestAndResolutionOrdersAreCorrect() {
        val oldSmall = photo("old-small", 5, "2020:01:01 00:00:00", 2, 2)
        val newLarge = photo("new-large", 50, "2025:01:01 00:00:00", 8, 8)
        val middle = photo("middle", 20, "2023:01:01 00:00:00", 4, 4)
        val source = listOf(middle, oldSmall, newLarge)

        assertIds(source, PhotoSort.NEWEST, "new-large", "middle", "old-small")
        assertIds(source, PhotoSort.OLDEST, "old-small", "middle", "new-large")
        assertIds(source, PhotoSort.LARGEST, "new-large", "middle", "old-small")
        assertIds(source, PhotoSort.SMALLEST, "old-small", "middle", "new-large")
        assertIds(source, PhotoSort.HIGHEST_RESOLUTION, "new-large", "middle", "old-small")
        assertIds(source, PhotoSort.LOWEST_RESOLUTION, "old-small", "middle", "new-large")
    }

    @Test
    fun captureDateAndLastModifiedFallbackShareTheSameTimeScale() {
        val captured2020 = photo("captured", captured = "2020:01:01 00:00:00")
        val modified2024 = photo("modified", captured = null).copy(
            lastModifiedMillis = 1_704_067_200_000L,
        )

        assertEquals(
            listOf("modified", "captured"),
            browsePhotos(
                listOf(captured2020, modified2024),
                PhotoBrowseQuery(PhotoSort.NEWEST),
            ).map { it.documentId },
        )
    }

    @Test
    fun multipleFiltersAreAndedAndEmptyResultIsValid() {
        val matching = photo(
            id = "matching",
            size = 25_000_000,
            captured = null,
            width = 5_000,
            height = 3_000,
            motion = MotionPhotoStatus.UNKNOWN,
            origin = DeviceOrigin.OTHER_DEVICE,
        )
        val wrongMotion = matching.copy(documentId = "wrong-motion", motionPhotoStatus = MotionPhotoStatus.MOTION)
        val wrongOrigin = matching.copy(documentId = "wrong-origin", deviceOrigin = DeviceOrigin.CURRENT_DEVICE)
        val tooSmall = matching.copy(documentId = "small", sizeBytes = 2L)
        val query = PhotoBrowseQuery(
            sort = PhotoSort.LARGEST,
            motion = BrowseMotionFilter.UNKNOWN,
            device = BrowseDeviceFilter.NON_CURRENT,
            minimumSizeBytes = 20_000_000,
            resolution = BrowseResolutionFilter.AT_LEAST_12_MP,
        )

        assertEquals(
            listOf("matching"),
            browsePhotos(listOf(wrongMotion, matching, wrongOrigin, tooSmall), query)
                .map { it.documentId },
        )
        assertEquals(emptyList<PhotoMetadata>(), browsePhotos(listOf(wrongMotion), query))
    }

    @Test
    fun tenThousandRowsFilterAndSortWithoutChangingSource() {
        val source = List(10_000) { index ->
            photo(
                id = index.toString().padStart(5, '0'),
                size = index.toLong(),
                captured = null,
                width = if (index % 2 == 0) 4_000 else 100,
                height = if (index % 2 == 0) 3_000 else 100,
                motion = if (index % 3 == 0) MotionPhotoStatus.MOTION else MotionPhotoStatus.UNKNOWN,
                origin = if (index % 5 == 0) DeviceOrigin.OTHER_DEVICE else DeviceOrigin.CURRENT_DEVICE,
            )
        }

        val result = browsePhotos(
            source,
            PhotoBrowseQuery(
                sort = PhotoSort.LARGEST,
                motion = BrowseMotionFilter.MOTION,
                device = BrowseDeviceFilter.OTHER,
                resolution = BrowseResolutionFilter.AT_LEAST_12_MP,
            ),
        )

        assertEquals(334, result.size)
        assertEquals("09990", result.first().documentId)
        assertEquals("00000", result.last().documentId)
        assertEquals("00000", source.first().documentId)
    }

    @Test
    fun viewerStartsAtTappedIndexKeepsExactOrderAndClampsEdges() {
        val ordered = listOf(photo("c"), photo("a"), photo("b"))
        val session = requireNotNull(
            PhotoViewerSession.create(PhotoViewerOrigin.MANUAL, ordered, "a")
        )

        assertEquals(1, session.currentPage)
        assertEquals(listOf("c", "a", "b"), session.photos.map { it.documentId })
        assertEquals("c", session.pageAtOffset(-100).documentId)
        assertEquals("b", session.pageAtOffset(100).documentId)
        assertEquals("b", session.moveTo(2).currentPhoto.documentId)
        assertNotSame(ordered, session.photos)
    }

    @Test
    fun viewerRejectsMissingTappedPhotoAndDuplicateIdentity() {
        val one = photo("one")

        assertNull(PhotoViewerSession.create(PhotoViewerOrigin.MANUAL, listOf(one), "missing"))
        assertNull(PhotoViewerSession.create(PhotoViewerOrigin.MANUAL, listOf(one, one), "one"))
    }

    @Test
    fun viewerSessionIsImmutableAcrossRapidPageChanges() {
        val photos = List(1_000) { photo("photo-$it") }
        var session = requireNotNull(
            PhotoViewerSession.create(PhotoViewerOrigin.COMPRESSION, photos, "photo-500")
        )
        val frozen = session.photos

        repeat(5_000) { index -> session = session.moveTo(index % photos.size) }

        assertSame(frozen, session.photos)
        assertEquals(999, frozen.lastIndex)
    }

    @Test
    fun selectionCapacitySummaryUsesMetadataOnly() {
        val result = selectionSummary(listOf(photo("a", 10), photo("b", 20), photo("c", null)))

        assertEquals(SelectionSummary(3, 30), result)
    }

    private fun assertIds(source: List<PhotoMetadata>, sort: PhotoSort, vararg expected: String) {
        assertEquals(
            expected.toList(),
            browsePhotos(source, PhotoBrowseQuery(sort)).map { it.documentId },
        )
    }

    private fun photo(
        id: String,
        size: Long? = 1,
        captured: String? = null,
        width: Int? = 1,
        height: Int? = 1,
        motion: MotionPhotoStatus = MotionPhotoStatus.NOT_MOTION,
        origin: DeviceOrigin = DeviceOrigin.UNKNOWN,
    ) = PhotoMetadata(
        documentId = id,
        documentUri = "content://document/$id",
        displayName = "$id.jpg",
        relativePath = "Pictures/$id.jpg",
        mimeType = "image/jpeg",
        sizeBytes = size,
        lastModifiedMillis = null,
        width = width,
        height = height,
        capturedAt = captured,
        motionPhotoStatus = motion,
        deviceOrigin = origin,
    )
}
