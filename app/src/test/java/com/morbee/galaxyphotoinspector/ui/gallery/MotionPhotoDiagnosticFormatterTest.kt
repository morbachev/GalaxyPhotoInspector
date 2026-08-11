package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.MotionContainerItemInfo
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoDiagnostic
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.MotionPrimaryFormat
import com.morbee.galaxyphotoinspector.domain.model.JpegSegmentEvidence
import com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence
import com.morbee.galaxyphotoinspector.domain.model.PostEoiEvidence
import com.morbee.galaxyphotoinspector.domain.model.ProviderColumnEvidence
import com.morbee.galaxyphotoinspector.domain.model.ProviderColumnState
import com.morbee.galaxyphotoinspector.domain.model.ProviderMetadataEvidence
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileEvidence
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileInvestigation
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileRelation
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionDataEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionDataFormat
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionInvestigation
import com.morbee.galaxyphotoinspector.domain.model.SamsungPhotoEditorEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPhotoDiagnosticFormatterTest {
    @Test
    fun reportContainsOnlySummarizedEvidenceRatherThanRawXmpOrImageData() {
        val report = MotionPhotoDiagnostic(
            documentUri = "content://selected/document/42",
            displayName = "sample.jpg",
            mimeType = "image/jpeg",
            fileSizeBytes = 10_000L,
            exifMake = "samsung",
            exifModel = "synthetic-model",
            exifSoftware = "synthetic-software",
            xmpSources = emptyList(),
            currentStatus = MotionPhotoStatus.UNKNOWN,
            currentReason = MotionPhotoReason.VIDEO_ISOBMFF_UNCONFIRMED,
            currentEvidence = MotionPhotoEvidence(
                xmpPresent = true,
                xmpSizeBytes = 512,
                namespaces = listOf("http://ns.google.com/photos/1.0/camera/"),
                relevantProperties = listOf(
                    "MotionPhoto=1",
                    "vendor#DeviceIdentifier=private-value",
                ),
                containerItems = listOf(
                    MotionContainerItemInfo("video/mp4", "MotionPhoto", 4_096L, null)
                ),
                motionPhotoValue = "1",
                motionPhotoVersion = "1",
                primaryFormat = MotionPrimaryFormat.JPEG,
                estimatedVideoStartOffset = 5_904L,
                estimatedVideoLengthBytes = 4_096L,
            ),
            boundedTailScanBytes = 10_000L,
            jpegStructure = JpegStructureEvidence(
                isJpeg = true,
                scanComplete = true,
                segments = listOf(
                    JpegSegmentEvidence(
                        markerName = "APP4",
                        markerCode = "0xFFE4",
                        offset = 12L,
                        totalLengthBytes = 40L,
                        prefixHex = "73 65 63 72 65 74",
                        prefixAscii = "private-file-name.jpg",
                    )
                ),
                eoiOffset = 9_000L,
                bytesAfterEoi = 1_000L,
                postEoi = PostEoiEvidence(
                    lengthBytes = 1_000L,
                    scannedBytes = 1_000L,
                    prefixHex = "00 00 00 10",
                    prefixAscii = "private-path-value",
                ),
            ),
            providerMetadata = ProviderMetadataEvidence(
                mediaStoreUriAvailable = true,
                mediaStoreColumns = listOf(
                    ProviderColumnEvidence(
                        columnName = "document_id",
                        state = ProviderColumnState.PRESENT,
                        safeSummary = "PRESENT_REDACTED",
                    )
                ),
            ),
            relatedFiles = RelatedFileInvestigation(
                scannedEntries = 2,
                files = listOf(
                    RelatedFileEvidence(
                        displayName = "private-related.mp4",
                        mimeType = "video/mp4",
                        sizeBytes = 120L,
                        relations = listOf(RelatedFileRelation.POSSIBLE_VIDEO_PAIR),
                    )
                ),
            ),
        )

        val text = report.toDiagnosticText()

        assertTrue(text.contains("Current result: UNKNOWN"))
        assertTrue(text.contains("Current reason: VIDEO_ISOBMFF_UNCONFIRMED"))
        assertTrue(text.contains("Estimated video start offset: 5904"))
        assertFalse(text.contains("content://selected/document/42"))
        assertFalse(text.contains("sample.jpg"))
        assertFalse(text.contains("private-value"))
        assertFalse(text.contains("private-file-name.jpg"))
        assertFalse(text.contains("private-path-value"))
        assertFalse(text.contains("00 00 00 10"))
        assertFalse(text.contains("private-related.mp4"))
        assertFalse(text.contains("Document URI"))
        assertFalse(text.contains("Display name"))
        assertFalse(text.contains("<x:xmpmeta"))
        assertFalse(text.contains("image bytes"))
        assertTrue(text.contains("APP4 0xFFE4"))
        assertTrue(text.contains("bytes after EOI: 1000"))
        assertTrue(text.contains("SAMSUNG_FORMAT_NOT_YET_IDENTIFIED"))
    }

    @Test
    fun samsungClipboardIncludesStructureButNeverRawPrivatePayload() {
        val secret = "private-original-path-/storage/emulated/0/DCIM/secret.jpg"
        val report = MotionPhotoDiagnostic(
            documentUri = "content://private/document",
            displayName = "secret.jpg",
            mimeType = "image/jpeg",
            fileSizeBytes = 1_000L,
            exifMake = null,
            exifModel = null,
            exifSoftware = null,
            xmpSources = emptyList(),
            currentStatus = MotionPhotoStatus.UNKNOWN,
            currentReason = MotionPhotoReason.XMP_NOT_FOUND,
            currentEvidence = MotionPhotoEvidence(),
            samsungInvestigation = SamsungMotionInvestigation(
                sefTrailer = SamsungSefTrailerEvidence(
                    state = SamsungSefTrailerState.STRUCTURE_CONFIRMED,
                    seftPresent = true,
                    sefhPresent = true,
                    photoEditor = SamsungPhotoEditorEvidence(
                        present = true,
                        payloadOffset = 100,
                        payloadLength = secret.length.toLong(),
                        structuredPayload = true,
                        motionRelatedKeys = listOf("MOTION_START_KEY_PRESENT"),
                    ),
                    motionData = SamsungMotionDataEvidence(
                        present = true,
                        payloadOffset = 200,
                        payloadLength = 12,
                        prefix = "mpv2",
                        format = SamsungMotionDataFormat.MPV2_REFERENCE,
                    ),
                ),
            ),
        )

        val text = report.toDiagnosticText()

        assertTrue(text.contains("SEFT present: true"))
        assertTrue(text.contains("0x0A30 MotionPhoto_Data"))
        assertTrue(text.contains("MOTION_START_KEY_PRESENT"))
        assertFalse(text.contains(secret))
        assertFalse(text.contains("content://private/document"))
        assertFalse(text.contains("secret.jpg"))
    }
}
