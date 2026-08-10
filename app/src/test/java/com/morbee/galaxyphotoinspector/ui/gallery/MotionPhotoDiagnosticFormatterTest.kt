package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.MotionContainerItemInfo
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoDiagnostic
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.MotionPrimaryFormat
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
        )

        val text = report.toDiagnosticText()

        assertTrue(text.contains("Current result: UNKNOWN"))
        assertTrue(text.contains("Current reason: VIDEO_ISOBMFF_UNCONFIRMED"))
        assertTrue(text.contains("Estimated video start offset: 5904"))
        assertFalse(text.contains("content://selected/document/42"))
        assertFalse(text.contains("sample.jpg"))
        assertFalse(text.contains("private-value"))
        assertFalse(text.contains("Document URI"))
        assertFalse(text.contains("Display name"))
        assertFalse(text.contains("<x:xmpmeta"))
        assertFalse(text.contains("image bytes"))
    }
}
