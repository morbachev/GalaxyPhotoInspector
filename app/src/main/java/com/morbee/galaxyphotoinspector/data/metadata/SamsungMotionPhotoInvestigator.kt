package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.ProviderColumnState
import com.morbee.galaxyphotoinspector.domain.model.ProviderMetadataEvidence
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileInvestigation
import com.morbee.galaxyphotoinspector.domain.model.SamsungEvidenceLevel
import com.morbee.galaxyphotoinspector.domain.model.SamsungInvestigationReason
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionDataFormat
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionInvestigation
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerState

/**
 * Samsung/Galaxy investigation is deliberately separate from the standard Format 1 detector.
 * It summarizes observed evidence and delegates production status to the strict binary detector.
 */
internal object SamsungMotionPhotoInvestigator {
    fun investigate(
        mimeType: String,
        jpeg: JpegStructureEvidence,
        provider: ProviderMetadataEvidence,
        relatedFiles: RelatedFileInvestigation,
        exifMake: String?,
        exifModel: String?,
        sefTrailer: SamsungSefTrailerEvidence = SamsungSefTrailerEvidence(),
    ): SamsungMotionInvestigation {
        if (!mimeType.equals("image/jpeg", ignoreCase = true)) {
            return SamsungMotionInvestigation(
                result = MotionPhotoStatus.UNKNOWN,
                reason = SamsungInvestigationReason.UNSUPPORTED_PRIMARY_FORMAT,
            )
        }
        if (!jpeg.isJpeg) {
            return SamsungMotionInvestigation(
                result = MotionPhotoStatus.UNKNOWN,
                reason = SamsungInvestigationReason.JPEG_STRUCTURE_UNAVAILABLE,
            )
        }

        val observations = linkedSetOf<String>()
        val appSegments = jpeg.segments.filter { it.markerName.startsWith("APP") }
        if (appSegments.any { it.classifications.isEmpty() }) {
            observations += "UNKNOWN_APP_SEGMENT_PRESENT"
        }
        if (appSegments.any { segment ->
                segment.classifications.any { it == "TEXT_TOKEN_SAMSUNG" }
            }
        ) {
            observations += "SAMSUNG_TEXT_TOKEN_IN_APP_SEGMENT"
        }
        if (appSegments.any { segment ->
                segment.classifications.any { it == "TEXT_TOKEN_MOTION" }
            }
        ) {
            observations += "MOTION_TEXT_TOKEN_IN_APP_SEGMENT"
        }
        jpeg.bytesAfterEoi?.takeIf { it > 0L }?.let {
            observations += "POST_EOI_DATA_PRESENT"
        }
        jpeg.postEoi?.signatures?.takeIf(List<String>::isNotEmpty)?.let {
            observations += "POST_EOI_KNOWN_SIGNATURE"
        }
        provider.mediaStoreColumns.firstOrNull { it.columnName == "oem_metadata" }?.let { column ->
            when (column.state) {
                ProviderColumnState.PRESENT -> observations += "MEDIASTORE_OEM_METADATA_PRESENT"
                ProviderColumnState.PERMISSION_DENIED ->
                    observations += "MEDIASTORE_OEM_METADATA_PERMISSION_DENIED"
                else -> Unit
            }
        }
        if (provider.providerXmpStatus != null) observations += "MEDIASTORE_XMP_PRESENT"
        if (relatedFiles.files.isNotEmpty()) observations += "RELATED_FILE_CANDIDATE_PRESENT"
        if (exifMake?.contains("samsung", ignoreCase = true) == true ||
            exifModel?.contains("samsung", ignoreCase = true) == true
        ) {
            observations += "SAMSUNG_EXIF_TEXT_PRESENT"
        }

        if (sefTrailer.seftPresent) observations += "SEFT_FOOTER_PRESENT"
        if (sefTrailer.sefhPresent) observations += "SEFH_DIRECTORY_PRESENT"
        if (sefTrailer.photoEditor.present) observations += "PHOTO_EDITOR_ENTRY_PRESENT"
        if (sefTrailer.motionData.present) observations += "MOTION_DATA_ENTRY_PRESENT"
        if (sefTrailer.motionVersion.present) observations += "MOTION_VERSION_ENTRY_PRESENT"

        val video = sefTrailer.motionData.video
        val productionResult = SamsungMotionPhotoDetector.detect(mimeType, jpeg, sefTrailer)
        val level = when {
            video.boundsValid && video.ftypPresent && video.moovPresent && video.mdatPresent &&
                video.videoTrackConfirmed ->
                SamsungEvidenceLevel.VIDEO_STRUCTURE_CONFIRMED
            video.boundsValid && sefTrailer.motionData.present ->
                SamsungEvidenceLevel.VIDEO_REFERENCE_CONFIRMED
            sefTrailer.motionData.present || sefTrailer.motionVersion.present ->
                SamsungEvidenceLevel.MOTION_METADATA_CONFIRMED
            sefTrailer.state == SamsungSefTrailerState.STRUCTURE_CONFIRMED ->
                SamsungEvidenceLevel.STRUCTURE_CONFIRMED
            observations.isNotEmpty() -> SamsungEvidenceLevel.OBSERVED
            else -> SamsungEvidenceLevel.NONE
        }
        val reason = when {
            productionResult.status == MotionPhotoStatus.MOTION ->
                SamsungInvestigationReason.SAMSUNG_MOTION_VIDEO_CONFIRMED
            sefTrailer.state == SamsungSefTrailerState.MALFORMED ->
                SamsungInvestigationReason.SEF_TRAILER_MALFORMED
            sefTrailer.state == SamsungSefTrailerState.READ_ERROR ->
                SamsungInvestigationReason.SEF_TRAILER_READ_ERROR
            sefTrailer.motionData.present &&
                sefTrailer.motionData.format == SamsungMotionDataFormat.UNKNOWN ->
                SamsungInvestigationReason.SAMSUNG_MOTION_DATA_UNSUPPORTED
            sefTrailer.motionData.present && video.boundsValid &&
                !(video.ftypPresent && video.moovPresent && video.mdatPresent) ->
                SamsungInvestigationReason.SAMSUNG_VIDEO_STRUCTURE_UNCONFIRMED
            sefTrailer.state == SamsungSefTrailerState.STRUCTURE_CONFIRMED ->
                SamsungInvestigationReason.SEF_STRUCTURE_DIAGNOSTIC_ONLY
            sefTrailer.state == SamsungSefTrailerState.NOT_PRESENT ->
                SamsungInvestigationReason.SEF_TRAILER_NOT_PRESENT
            else -> SamsungInvestigationReason.SAMSUNG_FORMAT_NOT_YET_IDENTIFIED
        }
        return SamsungMotionInvestigation(
            result = productionResult.status,
            reason = reason,
            evidenceLevel = level,
            observations = observations.take(MAX_SAMSUNG_OBSERVATIONS),
            sefTrailer = sefTrailer,
        )
    }
}

private const val MAX_SAMSUNG_OBSERVATIONS = 16
