package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPhotoDetectorTest {
    @Test
    fun formatOneMetadataAndBoundedVideoTrackAreMotion() {
        val result = detectJpeg(currentXmp(videoLength = VIDEO_LENGTH))

        assertEquals(MotionPhotoStatus.MOTION, result.status)
        assertEquals(MotionPhotoReason.CONFIRMED_FORMAT_1, result.reason)
        assertEquals(VIDEO_START, result.estimatedStillBytes)
        assertEquals(VIDEO_LENGTH, result.estimatedMotionBytes)
        assertEquals("1", result.evidence.motionPhotoValue)
        assertEquals("1", result.evidence.motionPhotoVersion)
        assertEquals(VIDEO_START, result.evidence.estimatedVideoStartOffset)
        assertEquals(true, result.evidence.videoIsobmffConfirmed)
        assertEquals(true, result.evidence.videoTrackConfirmed)
        assertEquals(2, result.evidence.containerItems.size)
        assertTrue(result.evidence.namespaces.contains(CAMERA_NS))
    }

    @Test
    fun oldMicroVideoMetadataIsNotAcceptedAsFormat10MotionPhoto() {
        val xmp = xmpDocument(
            descriptionAttributes = "Camera:MicroVideo=\"1\" Camera:MicroVideoOffset=\"4096\"",
            directory = "",
        )

        val result = MotionPhotoDetector.detect(xmp, "image/jpeg", FILE_SIZE) { _, _ ->
            error("Legacy metadata must not trigger a file-body probe")
        }

        assertEquals(MotionPhotoStatus.UNKNOWN, result.status)
        assertEquals(MotionPhotoReason.LEGACY_METADATA_ONLY, result.reason)
        assertTrue(result.evidence.legacyProperties.contains("MicroVideo"))
    }

    @Test
    fun motionPhotoPropertyInWrongNamespaceIsNotAccepted() {
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/"
                xmlns:rdf="$RDF_NS"
                xmlns:Wrong="https://example.invalid/camera/">
              <rdf:RDF><rdf:Description Wrong:MotionPhoto="1" Wrong:MotionPhotoVersion="1" /></rdf:RDF>
            </x:xmpmeta>
        """.trimIndent().encodeToByteArray()

        val result = MotionPhotoDetector.detect(xmp, "image/jpeg", FILE_SIZE) { _, _ ->
            error("Wrong namespace must not trigger a file-body probe")
        }

        assertEquals(MotionPhotoStatus.NOT_MOTION, result.status)
        assertEquals(MotionPhotoReason.MOTION_METADATA_NOT_PRESENT, result.reason)
        assertEquals(MotionDetectionOutcome.NEGATIVE, result.outcome)
    }

    @Test
    fun missingOrUnsupportedVersionIsUnknown() {
        val withoutVersion = currentXmp(VIDEO_LENGTH).decodeToString()
            .replace(" Camera:MotionPhotoVersion=\"1\"", "")
            .encodeToByteArray()
        val versionTwo = currentXmp(VIDEO_LENGTH).decodeToString()
            .replace("MotionPhotoVersion=\"1\"", "MotionPhotoVersion=\"2\"")
            .encodeToByteArray()

        assertEquals(
            MotionPhotoReason.VERSION_MISSING_OR_UNSUPPORTED,
            detectJpeg(withoutVersion).reason,
        )
        assertEquals(
            MotionPhotoReason.VERSION_MISSING_OR_UNSUPPORTED,
            detectJpeg(versionTwo).reason,
        )
    }

    @Test
    fun explicitNonOneMotionPhotoValueIsNotMotion() {
        val xmp = currentXmp(VIDEO_LENGTH).decodeToString()
            .replace("MotionPhoto=\"1\"", "MotionPhoto=\"0\"")
            .encodeToByteArray()

        val result = MotionPhotoDetector.detect(xmp, "image/jpeg", FILE_SIZE) { _, _ ->
            error("Disabled metadata must not trigger a file-body probe")
        }

        assertEquals(MotionPhotoStatus.NOT_MOTION, result.status)
        assertEquals(MotionPhotoReason.MOTION_DISABLED, result.reason)
    }

    @Test
    fun primaryMustBeFirstAndMotionPhotoMustBeUniqueAndLast() {
        val reversed = currentXmp(
            VIDEO_LENGTH,
            itemXml = motionItem(VIDEO_LENGTH) + primaryItem("image/jpeg"),
        )
        val duplicateMotion = currentXmp(
            VIDEO_LENGTH,
            itemXml = primaryItem("image/jpeg") + motionItem(1_024) + motionItem(VIDEO_LENGTH),
        )

        assertEquals(MotionPhotoStatus.UNKNOWN, detectJpeg(reversed).status)
        assertEquals(MotionPhotoStatus.UNKNOWN, detectJpeg(duplicateMotion).status)
    }

    @Test
    fun itemMimeMustMatchActualPrimaryMime() {
        val result = MotionPhotoDetector.detect(
            currentXmp(VIDEO_LENGTH, primaryMime = "image/heic", primaryPadding = 8),
            "image/jpeg",
            FILE_SIZE,
        ) { _, _ -> error("MIME mismatch must not trigger a file-body probe") }

        assertEquals(MotionPhotoStatus.UNKNOWN, result.status)
    }

    @Test
    fun ftypTextAwayFromTheFirstBoxIsNotAccepted() {
        val fakeProbe = ByteArray(64).apply {
            this[12] = 'f'.code.toByte()
            this[13] = 't'.code.toByte()
            this[14] = 'y'.code.toByte()
            this[15] = 'p'.code.toByte()
        }
        val result = MotionPhotoDetector.detect(
            currentXmp(VIDEO_LENGTH),
            "image/jpeg",
            FILE_SIZE,
        ) { offset, _ -> if (offset == 0L) jpegSignature() else fakeProbe }

        assertEquals(MotionPhotoStatus.UNKNOWN, result.status)
        assertEquals(MotionPhotoReason.VIDEO_ISOBMFF_UNCONFIRMED, result.reason)
        assertNull(result.estimatedMotionBytes)
    }

    @Test
    fun residualDeclarationWithoutAppendedVideoIsUnknown() {
        val result = MotionPhotoDetector.detect(
            currentXmp(VIDEO_LENGTH),
            "image/jpeg",
            FILE_SIZE,
        ) { offset, _ -> if (offset == 0L) jpegSignature() else ByteArray(64) }

        assertEquals(MotionPhotoStatus.UNKNOWN, result.status)
    }

    @Test
    fun heicRequiresTopLevelMpvdHeaderWithExactSize() {
        val xmp = currentXmp(VIDEO_LENGTH, primaryMime = "image/heic", primaryPadding = 8)
        val valid = detectIsoBmffImage(xmp, "image/heic", mpvdSize = VIDEO_LENGTH + 8)
        val wrongSize = detectIsoBmffImage(xmp, "image/heic", mpvdSize = VIDEO_LENGTH + 7)

        assertEquals(MotionPhotoStatus.MOTION, valid.status)
        assertEquals(MotionPhotoReason.CONFIRMED_FORMAT_1, valid.reason)
        assertEquals(MotionPhotoStatus.UNKNOWN, wrongSize.status)
    }

    @Test
    fun avifUsesTheSameMpvdRuleAsOtherIsoBmffImages() {
        val xmp = currentXmp(VIDEO_LENGTH, primaryMime = "image/avif", primaryPadding = 8)

        val result = detectIsoBmffImage(xmp, "image/avif", mpvdSize = VIDEO_LENGTH + 8)

        assertEquals(MotionPhotoStatus.MOTION, result.status)
        assertEquals(MotionPhotoReason.CONFIRMED_FORMAT_1, result.reason)
    }

    @Test
    fun heicOrAvifWithoutEightBytePrimaryPaddingIsUnknown() {
        val xmp = currentXmp(VIDEO_LENGTH, primaryMime = "image/heic", primaryPadding = null)

        assertEquals(
            MotionPhotoStatus.UNKNOWN,
            detectIsoBmffImage(xmp, "image/heic", VIDEO_LENGTH + 8).status,
        )
    }

    @Test
    fun malformedOrEntityBearingXmpIsUnknownWithoutExternalResolution() {
        val malformed = "<x:xmpmeta><rdf:Description>".encodeToByteArray()
        val entityBearing = """
            <!DOCTYPE x [<!ENTITY external SYSTEM "file:///not-read">]>
            <x>&external;</x>
        """.trimIndent().encodeToByteArray()

        val malformedResult =
            MotionPhotoDetector.detect(malformed, "image/jpeg", FILE_SIZE) { _, _ -> null }
        val entityResult =
            MotionPhotoDetector.detect(entityBearing, "image/jpeg", FILE_SIZE) { _, _ -> null }

        assertEquals(MotionPhotoStatus.UNKNOWN, malformedResult.status)
        assertEquals(MotionPhotoReason.XMP_PARSE_ERROR, malformedResult.reason)
        assertEquals(MotionPhotoStatus.UNKNOWN, entityResult.status)
        assertEquals(MotionPhotoReason.XMP_PARSE_ERROR, entityResult.reason)
    }

    @Test
    fun galaxyLikeXpacketAndApp1IdentifierParseWithoutWeakeningXmlSecurity() {
        val packet = byteArrayOf(0, 0x20) +
            "<?xpacket begin=\"\ufeff\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n".encodeToByteArray() +
            currentXmp(VIDEO_LENGTH) +
            "\n<?xpacket end=\"w\"?>\u0000\u0000".encodeToByteArray()
        val identifier = "http://ns.adobe.com/xap/1.0/\u0000".encodeToByteArray()

        val pureResult = detectJpeg(packet)
        val app1Result = detectJpeg(identifier + packet)

        assertEquals(MotionPhotoStatus.MOTION, pureResult.status)
        assertEquals("1", pureResult.evidence.motionPhotoValue)
        assertEquals(2, pureResult.evidence.containerItems.size)
        assertEquals(MotionPhotoStatus.MOTION, app1Result.status)
    }

    @Test
    fun directRdfListItemAttributesAreAccepted() {
        val directItems = """
            <rdf:li rdf:parseType="Resource" Item:Mime="image/jpeg"
                Item:Semantic="Primary" Item:Length="0" />
            <rdf:li rdf:parseType="Resource" Item:Mime="video/mp4"
                Item:Semantic="MotionPhoto" Item:Length="$VIDEO_LENGTH" />
        """.trimIndent()

        val result = detectJpeg(currentXmp(VIDEO_LENGTH, itemXml = directItems))

        assertEquals(MotionPhotoStatus.MOTION, result.status)
        assertEquals(2, result.evidence.containerItems.size)
    }

    @Test
    fun imageWithoutMotionMetadataIsNegativeForTheStandardDetector() {
        val xmp = xmpDocument(descriptionAttributes = "", directory = "")

        val result = MotionPhotoDetector.detect(xmp, "image/jpeg", FILE_SIZE) { _, _ ->
            error("No motion metadata must not trigger a file-body probe")
        }

        assertEquals(MotionPhotoStatus.NOT_MOTION, result.status)
        assertEquals(MotionPhotoReason.MOTION_METADATA_NOT_PRESENT, result.reason)
        assertEquals(MotionDetectionOutcome.NEGATIVE, result.outcome)
    }

    @Test
    fun absentXmpIsNegativeForTheStandardDetectorAndDoesNotProbeFileBody() {
        val result = MotionPhotoDetector.detect(null, "image/jpeg", FILE_SIZE) { _, _ ->
            error("Absent XMP must not trigger a file-body probe")
        }

        assertEquals(MotionPhotoStatus.NOT_MOTION, result.status)
        assertEquals(MotionPhotoReason.XMP_NOT_FOUND, result.reason)
        assertEquals(MotionDetectionOutcome.NEGATIVE, result.outcome)
        assertEquals(false, result.evidence.xmpPresent)
    }

    @Test
    fun oversizedXmpIsRejectedBeforeXmlParsing() {
        val result = MotionPhotoDetector.detect(
            ByteArray(1_048_577),
            "image/jpeg",
            FILE_SIZE,
        ) { _, _ -> error("Oversized XMP must not trigger a file-body probe") }

        assertEquals(MotionPhotoStatus.UNKNOWN, result.status)
        assertEquals(MotionPhotoReason.XMP_INVALID_SIZE, result.reason)
    }

    private fun detectJpeg(xmp: ByteArray): MotionPhotoResult = MotionPhotoDetector.detect(
        xmp = xmp,
        fileMimeType = "image/jpeg",
        fileSizeBytes = FILE_SIZE,
        readAt = { offset, count ->
            val file = ByteArray(FILE_SIZE.toInt()).also { bytes ->
                jpegSignature().copyInto(bytes)
                validVideo(VIDEO_LENGTH.toInt()).copyInto(bytes, VIDEO_START.toInt())
            }
            file.readRange(offset, count)
        },
    )

    private fun detectIsoBmffImage(
        xmp: ByteArray,
        mime: String,
        mpvdSize: Long,
    ): MotionPhotoResult = MotionPhotoDetector.detect(
        xmp = xmp,
        fileMimeType = mime,
        fileSizeBytes = FILE_SIZE,
        readAt = { offset, count ->
            val file = ByteArray(FILE_SIZE.toInt()).also { bytes ->
                isoBmffFileTypeBox().copyInto(bytes)
                boxHeader(mpvdSize, "mpvd").copyInto(bytes, (VIDEO_START - 8).toInt())
                validVideo(VIDEO_LENGTH.toInt()).copyInto(bytes, VIDEO_START.toInt())
            }
            file.readRange(offset, count)
        },
    )

    private fun currentXmp(
        videoLength: Long,
        primaryMime: String = "image/jpeg",
        primaryPadding: Long? = null,
        itemXml: String = primaryItem(primaryMime, primaryPadding) + motionItem(videoLength),
    ): ByteArray = xmpDocument(
        descriptionAttributes = "Camera:MotionPhoto=\"1\" Camera:MotionPhotoVersion=\"1\"",
        directory = """
            <Container:Directory>
              <rdf:Seq>$itemXml</rdf:Seq>
            </Container:Directory>
        """.trimIndent(),
    )

    private fun xmpDocument(descriptionAttributes: String, directory: String): ByteArray = """
        <x:xmpmeta xmlns:x="adobe:ns:meta/"
            xmlns:rdf="$RDF_NS"
            xmlns:Camera="$CAMERA_NS"
            xmlns:Container="$CONTAINER_NS"
            xmlns:Item="$ITEM_NS">
          <rdf:RDF>
            <rdf:Description $descriptionAttributes>
              $directory
            </rdf:Description>
          </rdf:RDF>
        </x:xmpmeta>
    """.trimIndent().encodeToByteArray()

    companion object {
        private const val FILE_SIZE = 10_000L
        private const val VIDEO_LENGTH = 4_096L
        private const val VIDEO_START = FILE_SIZE - VIDEO_LENGTH
        private const val RDF_NS = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
        private const val CAMERA_NS = "http://ns.google.com/photos/1.0/camera/"
        private const val CONTAINER_NS = "http://ns.google.com/photos/1.0/container/"
        private const val ITEM_NS = "http://ns.google.com/photos/1.0/container/item/"
    }
}

private fun primaryItem(mime: String, padding: Long? = null): String = """
    <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="$mime" Item:Semantic="Primary" Item:Length="0"${padding?.let { " Item:Padding=\"$it\"" }.orEmpty()} />
    </rdf:li>
""".trimIndent()

private fun motionItem(length: Long): String = """
    <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$length" />
    </rdf:li>
""".trimIndent()

private fun jpegSignature() = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())

private fun isoBmffFileTypeBox() = byteArrayOf(
    0, 0, 0, 24,
    'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
    'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
    0, 0, 0, 0,
    'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), '2'.code.toByte(),
    'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '1'.code.toByte(),
)

private fun boxHeader(size: Long, type: String) = byteArrayOf(
    ((size ushr 24) and 0xff).toByte(),
    ((size ushr 16) and 0xff).toByte(),
    ((size ushr 8) and 0xff).toByte(),
    (size and 0xff).toByte(),
    type[0].code.toByte(),
    type[1].code.toByte(),
    type[2].code.toByte(),
    type[3].code.toByte(),
)

private fun validVideo(totalBytes: Int): ByteArray {
    val hdlr = testBox("hdlr", ByteArray(8) + "vide".encodeToByteArray())
    val moov = testBox("moov", testBox("trak", testBox("mdia", hdlr)))
    val ftyp = isoBmffFileTypeBox()
    val mdatPayload = ByteArray(totalBytes - ftyp.size - moov.size - 8)
    return ftyp + moov + testBox("mdat", mdatPayload)
}

private fun testBox(type: String, payload: ByteArray): ByteArray =
    boxHeader((8 + payload.size).toLong(), type) + payload

private fun ByteArray.readRange(offset: Long, count: Int): ByteArray? {
    if (offset < 0L || count < 0 || offset >= size) return null
    return copyOfRange(offset.toInt(), minOf(size, offset.toInt() + count))
}
