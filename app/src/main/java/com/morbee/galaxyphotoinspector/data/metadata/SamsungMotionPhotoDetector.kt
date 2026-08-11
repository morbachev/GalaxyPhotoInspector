package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.MotionPrimaryFormat
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionDataFormat
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerState

/** Production Samsung detector. It uses binary structure only, never device-name heuristics. */
internal object SamsungMotionPhotoDetector {
    fun detect(
        mimeType: String,
        jpeg: JpegStructureEvidence,
        sefTrailer: SamsungSefTrailerEvidence,
    ): MotionPhotoResult {
        val video = sefTrailer.motionData.video
        val evidence = MotionPhotoEvidence(
            primaryFormat = if (mimeType.equals("image/jpeg", true)) {
                MotionPrimaryFormat.JPEG
            } else {
                MotionPrimaryFormat.UNKNOWN
            },
            primaryStructureConfirmed = jpeg.isJpeg && jpeg.scanComplete && jpeg.eoiOffset != null,
            videoIsobmffConfirmed = video.boundsValid && video.ftypPresent &&
                video.moovPresent && video.mdatPresent,
            videoTrackConfirmed = video.videoTrackConfirmed,
            estimatedVideoStartOffset = video.offset,
            estimatedVideoLengthBytes = video.length,
        )
        if (!mimeType.equals("image/jpeg", ignoreCase = true)) {
            return MotionPhotoResult(
                status = MotionPhotoStatus.UNKNOWN,
                reason = MotionPhotoReason.UNSUPPORTED_MOTION_FORMAT,
                evidence = evidence,
                outcome = MotionDetectionOutcome.NOT_APPLICABLE,
            )
        }
        if (!jpeg.isJpeg || !jpeg.scanComplete || jpeg.eoiOffset == null) {
            return MotionPhotoResult(
                status = MotionPhotoStatus.UNKNOWN,
                reason = MotionPhotoReason.SCAN_INCOMPLETE,
                evidence = evidence,
                outcome = MotionDetectionOutcome.INDETERMINATE,
            )
        }

        val confirmed = sefTrailer.state == SamsungSefTrailerState.STRUCTURE_CONFIRMED &&
            sefTrailer.seftPresent && sefTrailer.sefhPresent &&
            sefTrailer.entries.count { it.tagId == TAG_MOTION_DATA } == 1 &&
            sefTrailer.motionData.present &&
            sefTrailer.motionData.format in SUPPORTED_MOTION_DATA_FORMATS &&
            video.offset != null && video.length != null && video.length > 0L &&
            video.boundsValid && video.ftypPresent && video.moovPresent &&
            video.mdatPresent && video.videoTrackConfirmed && video.issue == null

        return if (confirmed) {
            MotionPhotoResult(
                status = MotionPhotoStatus.MOTION,
                reason = MotionPhotoReason.SAMSUNG_SEFT_MOTION_VIDEO_CONFIRMED,
                evidence = evidence,
                outcome = MotionDetectionOutcome.POSITIVE,
                estimatedStillBytes = video.offset,
                estimatedMotionBytes = video.length,
            )
        } else when {
            sefTrailer.state == SamsungSefTrailerState.NOT_PRESENT &&
                jpeg.bytesAfterEoi == 0L -> MotionPhotoResult(
                status = MotionPhotoStatus.NOT_MOTION,
                reason = MotionPhotoReason.NO_SUPPORTED_MOTION_STRUCTURE,
                evidence = evidence,
                outcome = MotionDetectionOutcome.NEGATIVE,
            )
            sefTrailer.state == SamsungSefTrailerState.STRUCTURE_CONFIRMED &&
                !sefTrailer.motionData.present && sefTrailer.issues.isEmpty() -> MotionPhotoResult(
                status = MotionPhotoStatus.NOT_MOTION,
                reason = MotionPhotoReason.NO_SUPPORTED_MOTION_STRUCTURE,
                evidence = evidence,
                outcome = MotionDetectionOutcome.NEGATIVE,
            )
            sefTrailer.state == SamsungSefTrailerState.MALFORMED ||
                sefTrailer.state == SamsungSefTrailerState.READ_ERROR -> MotionPhotoResult(
                status = MotionPhotoStatus.UNKNOWN,
                reason = MotionPhotoReason.SEFT_STRUCTURE_INVALID,
                evidence = evidence,
                outcome = MotionDetectionOutcome.INDETERMINATE,
            )
            sefTrailer.motionData.present -> MotionPhotoResult(
                status = MotionPhotoStatus.UNKNOWN,
                reason = MotionPhotoReason.VIDEO_STRUCTURE_AMBIGUOUS,
                evidence = evidence,
                outcome = MotionDetectionOutcome.INDETERMINATE,
            )
            else -> MotionPhotoResult(
                status = MotionPhotoStatus.UNKNOWN,
                reason = MotionPhotoReason.VIDEO_STRUCTURE_AMBIGUOUS,
                evidence = evidence,
                outcome = MotionDetectionOutcome.INDETERMINATE,
            )
        }
    }
}

internal fun mergeMotionPhotoResults(
    standard: MotionPhotoResult,
    samsung: MotionPhotoResult,
): MotionPhotoResult {
    val results = listOf(standard, samsung)
    val positive = results.firstOrNull { it.outcome == MotionDetectionOutcome.POSITIVE }
    val explicitNegativeConflict = positive != null && results.any {
        it.outcome == MotionDetectionOutcome.NEGATIVE &&
            it.reason == MotionPhotoReason.MOTION_DISABLED
    }
    if (explicitNegativeConflict) {
        return MotionPhotoResult(
            status = MotionPhotoStatus.UNKNOWN,
            reason = MotionPhotoReason.DETECTOR_EVIDENCE_CONFLICT,
            evidence = requireNotNull(positive).evidence,
            outcome = MotionDetectionOutcome.INDETERMINATE,
        )
    }
    if (positive != null) return positive
    val indeterminate = results.firstOrNull {
        it.outcome == MotionDetectionOutcome.INDETERMINATE
    }
    if (indeterminate != null) return indeterminate
    val negatives = results.filter { it.outcome == MotionDetectionOutcome.NEGATIVE }
    if (negatives.isNotEmpty()) {
        return MotionPhotoResult(
            status = MotionPhotoStatus.NOT_MOTION,
            reason = if (standard.reason == MotionPhotoReason.MOTION_DISABLED) {
                MotionPhotoReason.MOTION_DISABLED
            } else {
                MotionPhotoReason.NO_MOTION_METADATA_OR_VIDEO
            },
            evidence = standard.evidence,
            outcome = MotionDetectionOutcome.NEGATIVE,
        )
    }
    return MotionPhotoResult(
        status = MotionPhotoStatus.UNKNOWN,
        reason = MotionPhotoReason.UNSUPPORTED_MOTION_FORMAT,
        evidence = standard.evidence,
        outcome = MotionDetectionOutcome.NOT_APPLICABLE,
    )
}

private const val TAG_MOTION_DATA = 0x0a30
private val SUPPORTED_MOTION_DATA_FORMATS = setOf(
    SamsungMotionDataFormat.MPV2_REFERENCE,
    SamsungMotionDataFormat.EMBEDDED_VIDEO,
)
