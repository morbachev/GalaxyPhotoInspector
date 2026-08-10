package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionPhotoDetectorTest {
    @Test
    fun currentContainerXmpAndConfirmedVideoBecomeMotionPhoto() {
        val result = MotionPhotoDetector.detect(
            xmp = currentXmp(videoLength = 4_096L),
            fileSizeBytes = 10_000L,
            readAt = { offset, _ ->
                assertEquals(5_904L, offset)
                isoBmffSignature()
            },
        )

        assertEquals(MotionPhotoStatus.MOTION, result.status)
        assertEquals(5_904L, result.estimatedStillBytes)
        assertEquals(4_096L, result.estimatedMotionBytes)
    }

    @Test
    fun legacyMicroVideoOffsetIsAcceptedOnlyWhenVideoIsConfirmed() {
        val xmp = """
            <rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoOffset="2048" />
        """.trimIndent().encodeToByteArray()

        val result = MotionPhotoDetector.detect(xmp, 8_000L) { _, _ -> isoBmffSignature() }

        assertEquals(MotionPhotoStatus.MOTION, result.status)
        assertEquals(2_048L, result.estimatedMotionBytes)
    }

    @Test
    fun declarationWithoutVideoSignatureIsUnknownNotMotion() {
        val result = MotionPhotoDetector.detect(
            xmp = currentXmp(4_096L),
            fileSizeBytes = 10_000L,
            readAt = { _, _ -> ByteArray(64) },
        )

        assertEquals(MotionPhotoStatus.UNKNOWN, result.status)
        assertNull(result.estimatedMotionBytes)
    }

    @Test
    fun explicitDisabledValueOverridesResidualContainerMetadata() {
        val xmp = """
            <rdf:Description Camera:MotionPhoto="0" />
            <Container:Item Item:Semantic="MotionPhoto" Item:Length="4096" />
        """.trimIndent().encodeToByteArray()

        val result = MotionPhotoDetector.detect(xmp, 10_000L) { _, _ -> isoBmffSignature() }

        assertEquals(MotionPhotoStatus.NOT_MOTION, result.status)
    }

    @Test
    fun imageWithoutMotionMetadataIsNotMotionPhoto() {
        val result = MotionPhotoDetector.detect(
            xmp = "<rdf:Description />".encodeToByteArray(),
            fileSizeBytes = 1_000L,
            readAt = { _, _ -> error("must not read file body") },
        )

        assertEquals(MotionPhotoStatus.NOT_MOTION, result.status)
    }

    private fun currentXmp(videoLength: Long) = """
        <x:xmpmeta>
          <rdf:Description Camera:MotionPhoto="1" Camera:MotionPhotoVersion="1" />
          <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$videoLength" />
        </x:xmpmeta>
    """.trimIndent().encodeToByteArray()

    private fun isoBmffSignature() = byteArrayOf(
        0, 0, 0, 24,
        'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
        'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
    )
}
