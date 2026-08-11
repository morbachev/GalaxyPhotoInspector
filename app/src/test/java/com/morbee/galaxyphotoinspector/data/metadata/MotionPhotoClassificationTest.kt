package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class MotionPhotoClassificationTest {
    @Test
    fun ordinaryJpegRequiresTwoNegativeDetectors() {
        val result = mergeMotionPhotoResults(
            result(MotionPhotoStatus.NOT_MOTION, MotionPhotoReason.XMP_NOT_FOUND, MotionDetectionOutcome.NEGATIVE),
            result(
                MotionPhotoStatus.NOT_MOTION,
                MotionPhotoReason.NO_SUPPORTED_MOTION_STRUCTURE,
                MotionDetectionOutcome.NEGATIVE,
            ),
        )

        assertEquals(MotionPhotoStatus.NOT_MOTION, result.status)
        assertEquals(MotionPhotoReason.NO_MOTION_METADATA_OR_VIDEO, result.reason)
    }

    @Test
    fun verifiedSamsungMotionWinsOverMissingStandardXmp() {
        val result = mergeMotionPhotoResults(
            result(MotionPhotoStatus.NOT_MOTION, MotionPhotoReason.XMP_NOT_FOUND, MotionDetectionOutcome.NEGATIVE),
            result(
                MotionPhotoStatus.MOTION,
                MotionPhotoReason.SAMSUNG_SEFT_MOTION_VIDEO_CONFIRMED,
                MotionDetectionOutcome.POSITIVE,
            ),
        )

        assertEquals(MotionPhotoStatus.MOTION, result.status)
        assertEquals(MotionPhotoReason.SAMSUNG_SEFT_MOTION_VIDEO_CONFIRMED, result.reason)
    }

    @Test
    fun malformedSamsungEvidencePreventsAnOrdinaryClassification() {
        val result = mergeMotionPhotoResults(
            result(MotionPhotoStatus.NOT_MOTION, MotionPhotoReason.XMP_NOT_FOUND, MotionDetectionOutcome.NEGATIVE),
            result(
                MotionPhotoStatus.UNKNOWN,
                MotionPhotoReason.SEFT_STRUCTURE_INVALID,
                MotionDetectionOutcome.INDETERMINATE,
            ),
        )

        assertEquals(MotionPhotoStatus.UNKNOWN, result.status)
        assertEquals(MotionPhotoReason.SEFT_STRUCTURE_INVALID, result.reason)
    }

    @Test
    fun explicitDisabledMetadataConflictingWithVerifiedSamsungMotionIsUnknown() {
        val result = mergeMotionPhotoResults(
            result(
                MotionPhotoStatus.NOT_MOTION,
                MotionPhotoReason.MOTION_DISABLED,
                MotionDetectionOutcome.NEGATIVE,
            ),
            result(
                MotionPhotoStatus.MOTION,
                MotionPhotoReason.SAMSUNG_SEFT_MOTION_VIDEO_CONFIRMED,
                MotionDetectionOutcome.POSITIVE,
            ),
        )

        assertEquals(MotionPhotoStatus.UNKNOWN, result.status)
        assertEquals(MotionPhotoReason.DETECTOR_EVIDENCE_CONFLICT, result.reason)
    }

    private fun result(
        status: MotionPhotoStatus,
        reason: MotionPhotoReason,
        outcome: MotionDetectionOutcome,
    ) = MotionPhotoResult(status, reason, MotionPhotoEvidence(), outcome)
}
