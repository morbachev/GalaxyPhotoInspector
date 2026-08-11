package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.JpegSegmentEvidence
import com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PostEoiEvidence
import com.morbee.galaxyphotoinspector.domain.model.ProviderColumnEvidence
import com.morbee.galaxyphotoinspector.domain.model.ProviderColumnState
import com.morbee.galaxyphotoinspector.domain.model.ProviderMetadataEvidence
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileEvidence
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileInvestigation
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileRelation
import com.morbee.galaxyphotoinspector.domain.model.SamsungInvestigationReason
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionDataEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionDataFormat
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerState
import com.morbee.galaxyphotoinspector.domain.model.SamsungVideoEvidence
import org.junit.Assert.assertEquals
import org.junit.Test

class SamsungMotionPhotoInvestigatorTest {
    @Test
    fun unknownAppSignatureIsEvidenceOnlyAndNeverMotion() {
        val result = investigate(
            jpeg = jpeg(
                segments = listOf(
                    JpegSegmentEvidence("APP4", "0xFFE4", 2L, 20L)
                )
            )
        )

        assertOrdinary(result.result, result.reason)
    }

    @Test
    fun postEoiDataAloneNeverPromotesToMotion() {
        val result = investigate(
            jpeg = jpeg(
                bytesAfterEoi = 512L,
                postEoi = PostEoiEvidence(512L, 512L, signatures = listOf("JPEG_SOI@0")),
            )
        )

        assertUnknown(result.result, result.reason)
    }

    @Test
    fun relatedVideoPairAloneNeverPromotesToMotion() {
        val related = RelatedFileInvestigation(
            scannedEntries = 2,
            files = listOf(
                RelatedFileEvidence(
                    displayName = "synthetic.mp4",
                    mimeType = "video/mp4",
                    sizeBytes = 123L,
                    relations = listOf(RelatedFileRelation.POSSIBLE_VIDEO_PAIR),
                )
            ),
        )

        val result = investigate(related = related)

        assertOrdinary(result.result, result.reason)
    }

    @Test
    fun samsungMakeAndModelAloneNeverPromoteToMotion() {
        val result = SamsungMotionPhotoInvestigator.investigate(
            mimeType = "image/jpeg",
            jpeg = jpeg(),
            provider = ProviderMetadataEvidence(),
            relatedFiles = RelatedFileInvestigation(),
            exifMake = "SAMSUNG",
            exifModel = "synthetic Galaxy",
        )

        assertOrdinary(result.result, result.reason)
    }

    @Test
    fun publicOemMetadataPresenceStillRemainsUnknown() {
        val provider = ProviderMetadataEvidence(
            mediaStoreUriAvailable = true,
            mediaStoreColumns = listOf(
                ProviderColumnEvidence(
                    "oem_metadata",
                    ProviderColumnState.PRESENT,
                    "bytes=32; format=JSON_LIKE; technicalKeys=motion",
                )
            ),
        )

        val result = investigate(provider = provider)

        assertOrdinary(result.result, result.reason)
    }

    @Test
    fun confirmedSefAndVideoStructureStillNeverPromoteProductionStatus() {
        val sef = SamsungSefTrailerEvidence(
            state = SamsungSefTrailerState.STRUCTURE_CONFIRMED,
            seftPresent = true,
            sefhPresent = true,
            motionData = SamsungMotionDataEvidence(
                present = true,
                format = SamsungMotionDataFormat.MPV2_REFERENCE,
                video = SamsungVideoEvidence(
                    offset = 102L,
                    length = 512L,
                    boundsValid = true,
                    ftypPresent = true,
                    moovPresent = true,
                    mdatPresent = true,
                ),
            ),
        )

        val result = SamsungMotionPhotoInvestigator.investigate(
            mimeType = "image/jpeg",
            jpeg = jpeg(),
            provider = ProviderMetadataEvidence(),
            relatedFiles = RelatedFileInvestigation(),
            exifMake = null,
            exifModel = null,
            sefTrailer = sef,
        )

        assertEquals(MotionPhotoStatus.UNKNOWN, result.result)
    }

    private fun investigate(
        jpeg: JpegStructureEvidence = jpeg(),
        provider: ProviderMetadataEvidence = ProviderMetadataEvidence(),
        related: RelatedFileInvestigation = RelatedFileInvestigation(),
    ) = SamsungMotionPhotoInvestigator.investigate(
        mimeType = "image/jpeg",
        jpeg = jpeg,
        provider = provider,
        relatedFiles = related,
        exifMake = null,
        exifModel = null,
    )

    private fun assertOrdinary(
        status: MotionPhotoStatus,
        reason: SamsungInvestigationReason,
    ) {
        assertEquals(MotionPhotoStatus.NOT_MOTION, status)
        assertEquals(SamsungInvestigationReason.SEF_TRAILER_NOT_PRESENT, reason)
    }

    private fun assertUnknown(
        status: MotionPhotoStatus,
        reason: SamsungInvestigationReason,
    ) {
        assertEquals(MotionPhotoStatus.UNKNOWN, status)
        assertEquals(SamsungInvestigationReason.SEF_TRAILER_NOT_PRESENT, reason)
    }
}

private fun jpeg(
    segments: List<JpegSegmentEvidence> = emptyList(),
    bytesAfterEoi: Long = 0L,
    postEoi: PostEoiEvidence? = null,
) = JpegStructureEvidence(
    isJpeg = true,
    scanComplete = true,
    segments = segments,
    eoiOffset = 100L,
    bytesAfterEoi = bytesAfterEoi,
    postEoi = postEoi,
)
