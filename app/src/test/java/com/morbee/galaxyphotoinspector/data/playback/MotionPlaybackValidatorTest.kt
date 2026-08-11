package com.morbee.galaxyphotoinspector.data.playback

import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionPlaybackValidatorTest {
    @Test
    fun exactCurrentIdentityAndStructureProduceTheBoundedRange() {
        val result = MotionPlaybackValidator.validate(
            snapshot = snapshot(),
            before = current(),
            after = current(),
            descriptorSize = FILE_SIZE,
            structure = verifiedStructure(),
        )

        assertEquals(VerifiedPlaybackRange(VIDEO_OFFSET, VIDEO_LENGTH), result)
    }

    @Test
    fun changedIdentityFailsClosed() {
        listOf(
            current().copy(displayName = "changed.jpg"),
            current().copy(mimeType = "image/heic"),
            current().copy(sizeBytes = FILE_SIZE + 1L),
            current().copy(lastModifiedMillis = 2L),
        ).forEach { changed ->
            assertNull(
                MotionPlaybackValidator.validate(
                    snapshot(),
                    before = changed,
                    after = changed,
                    descriptorSize = changed.sizeBytes ?: FILE_SIZE,
                    structure = verifiedStructure(),
                )
            )
        }
    }

    @Test
    fun replacementBetweenQueriesFailsClosed() {
        assertNull(
            MotionPlaybackValidator.validate(
                snapshot(),
                before = current(),
                after = current().copy(lastModifiedMillis = 2L),
                descriptorSize = FILE_SIZE,
                structure = verifiedStructure(),
            )
        )
    }

    @Test
    fun changedOrUnconfirmedMotionStructureFailsClosed() {
        listOf(
            verifiedStructure().copy(status = MotionPhotoStatus.UNKNOWN),
            verifiedStructure().copy(videoOffset = VIDEO_OFFSET + 1L),
            verifiedStructure().copy(videoLength = VIDEO_LENGTH - 1L),
        ).forEach { changed ->
            assertNull(
                MotionPlaybackValidator.validate(
                    snapshot(), current(), current(), FILE_SIZE, changed
                )
            )
        }
    }

    @Test
    fun invalidAndOverflowingRangesFailClosed() {
        listOf(
            snapshot().copy(videoOffset = 0L),
            snapshot().copy(videoLength = 0L),
            snapshot().copy(videoOffset = FILE_SIZE - 1L, videoLength = 2L),
            snapshot().copy(videoOffset = Long.MAX_VALUE, videoLength = Long.MAX_VALUE),
        ).forEach { invalid ->
            assertNull(
                MotionPlaybackValidator.validate(
                    invalid,
                    current(),
                    current(),
                    FILE_SIZE,
                    verifiedStructure().copy(
                        videoOffset = invalid.videoOffset,
                        videoLength = invalid.videoLength,
                    ),
                )
            )
        }
    }

    private fun snapshot() = MotionPlaybackSnapshot(
        documentId = "primary:DCIM/Camera/photo.jpg",
        documentUri = "content://documents/tree/root/document/photo",
        displayName = "photo.jpg",
        mimeType = "image/jpeg",
        sizeBytes = FILE_SIZE,
        lastModifiedMillis = 1L,
        status = MotionPhotoStatus.MOTION,
        videoOffset = VIDEO_OFFSET,
        videoLength = VIDEO_LENGTH,
    )

    private fun current() = CurrentPlaybackDocument(
        documentId = "primary:DCIM/Camera/photo.jpg",
        displayName = "photo.jpg",
        mimeType = "image/jpeg",
        sizeBytes = FILE_SIZE,
        lastModifiedMillis = 1L,
    )

    private fun verifiedStructure() = VerifiedMotionStructure(
        status = MotionPhotoStatus.MOTION,
        videoOffset = VIDEO_OFFSET,
        videoLength = VIDEO_LENGTH,
    )

    private companion object {
        const val FILE_SIZE = 10_000L
        const val VIDEO_OFFSET = 8_000L
        const val VIDEO_LENGTH = 2_000L
    }
}
