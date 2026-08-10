package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.ProviderColumnState
import com.morbee.galaxyphotoinspector.domain.model.ProviderMetadataEvidence
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileInvestigation
import com.morbee.galaxyphotoinspector.domain.model.SamsungEvidenceLevel
import com.morbee.galaxyphotoinspector.domain.model.SamsungInvestigationReason
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionInvestigation

/**
 * Samsung/Galaxy investigation is deliberately separate from the standard Format 1 detector.
 * It only summarizes observed evidence and can never promote a file to MOTION.
 */
internal object SamsungMotionPhotoInvestigator {
    fun investigate(
        mimeType: String,
        jpeg: JpegStructureEvidence,
        provider: ProviderMetadataEvidence,
        relatedFiles: RelatedFileInvestigation,
        exifMake: String?,
        exifModel: String?,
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
            observations += "POST_EOI_KNOWN_OR_BOX_LIKE_SIGNATURE"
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

        val level = when {
            observations.any { observation ->
                observation.startsWith("SAMSUNG_") ||
                    observation.startsWith("MEDIASTORE_OEM_METADATA_PRESENT")
            } -> SamsungEvidenceLevel.UNCONFIRMED
            observations.isNotEmpty() -> SamsungEvidenceLevel.OBSERVED
            else -> SamsungEvidenceLevel.NONE
        }
        return SamsungMotionInvestigation(
            result = MotionPhotoStatus.UNKNOWN,
            reason = SamsungInvestigationReason.SAMSUNG_FORMAT_NOT_YET_IDENTIFIED,
            evidenceLevel = level,
            observations = observations.take(MAX_SAMSUNG_OBSERVATIONS),
        )
    }
}

private const val MAX_SAMSUNG_OBSERVATIONS = 16
