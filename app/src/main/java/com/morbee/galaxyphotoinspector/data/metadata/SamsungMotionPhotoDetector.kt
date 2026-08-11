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
        val confirmed = mimeType.equals("image/jpeg", ignoreCase = true) &&
            jpeg.isJpeg && jpeg.scanComplete && jpeg.eoiOffset != null &&
            sefTrailer.state == SamsungSefTrailerState.STRUCTURE_CONFIRMED &&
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
                estimatedStillBytes = video.offset,
                estimatedMotionBytes = video.length,
            )
        } else {
            MotionPhotoResult(
                status = MotionPhotoStatus.UNKNOWN,
                reason = MotionPhotoReason.VIDEO_TRACK_UNCONFIRMED,
                evidence = evidence,
            )
        }
    }
}

internal fun mergeMotionPhotoResults(
    standard: MotionPhotoResult,
    samsung: MotionPhotoResult,
): MotionPhotoResult {
    if (standard.status == MotionPhotoStatus.NOT_MOTION &&
        samsung.status == MotionPhotoStatus.MOTION
    ) {
        return MotionPhotoResult(
            status = MotionPhotoStatus.UNKNOWN,
            reason = MotionPhotoReason.DETECTOR_EVIDENCE_CONFLICT,
            evidence = samsung.evidence,
        )
    }
    return when {
        standard.status == MotionPhotoStatus.MOTION -> standard
        samsung.status == MotionPhotoStatus.MOTION -> samsung
        standard.status == MotionPhotoStatus.NOT_MOTION -> standard
        else -> standard
    }
}

private const val TAG_MOTION_DATA = 0x0a30
private val SUPPORTED_MOTION_DATA_FORMATS = setOf(
    SamsungMotionDataFormat.MPV2_REFERENCE,
    SamsungMotionDataFormat.EMBEDDED_VIDEO,
)
