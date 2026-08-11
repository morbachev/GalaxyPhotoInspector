package com.morbee.galaxyphotoinspector.domain.model

@JvmInline
value class TreeReference(val value: String)

data class FolderAccess(
    val tree: TreeReference,
    val canWrite: Boolean,
    val displayName: String? = null,
    val documentId: String? = null,
)

enum class MotionPhotoStatus {
    MOTION,
    NOT_MOTION,
    UNKNOWN,
}

enum class MotionPhotoReason {
    CONFIRMED_FORMAT_1,
    SAMSUNG_SEFT_MOTION_VIDEO_CONFIRMED,
    DETECTOR_EVIDENCE_CONFLICT,
    NO_MOTION_METADATA_OR_VIDEO,
    NO_SUPPORTED_MOTION_STRUCTURE,
    SEFT_STRUCTURE_INVALID,
    VIDEO_STRUCTURE_AMBIGUOUS,
    SCAN_INCOMPLETE,
    UNSUPPORTED_MOTION_FORMAT,
    XMP_NOT_FOUND,
    XMP_INVALID_SIZE,
    XMP_PARSE_ERROR,
    MOTION_METADATA_NOT_PRESENT,
    MOTION_DISABLED,
    MOTION_PROPERTY_INVALID,
    VERSION_MISSING_OR_UNSUPPORTED,
    LEGACY_METADATA_ONLY,
    CONTAINER_INVALID,
    MIME_MISMATCH,
    FILE_SIZE_UNAVAILABLE,
    VIDEO_LENGTH_INVALID,
    PRIMARY_STRUCTURE_UNCONFIRMED,
    VIDEO_ISOBMFF_UNCONFIRMED,
    VIDEO_TRACK_UNCONFIRMED,
    UNSUPPORTED_FORMAT,
    READ_ERROR,
    NOT_ANALYZED,
}

enum class MotionPrimaryFormat {
    JPEG,
    HEIC,
    AVIF,
    UNKNOWN,
}

data class MotionContainerItemInfo(
    val mime: String,
    val semantic: String,
    val lengthBytes: Long?,
    val paddingBytes: Long?,
)

data class MotionPhotoEvidence(
    val xmpPresent: Boolean = false,
    val xmpSizeBytes: Int? = null,
    val namespaces: List<String> = emptyList(),
    val relevantProperties: List<String> = emptyList(),
    val containerItems: List<MotionContainerItemInfo> = emptyList(),
    val motionPhotoValue: String? = null,
    val motionPhotoVersion: String? = null,
    val legacyProperties: List<String> = emptyList(),
    val primaryFormat: MotionPrimaryFormat = MotionPrimaryFormat.UNKNOWN,
    val primaryStructureConfirmed: Boolean? = null,
    val motionPhotoVideoDataBoxConfirmed: Boolean? = null,
    val videoIsobmffConfirmed: Boolean? = null,
    val videoTrackConfirmed: Boolean? = null,
    val estimatedVideoStartOffset: Long? = null,
    val estimatedVideoLengthBytes: Long? = null,
)

data class MotionXmpSourceInfo(
    val source: String,
    val sizeBytes: Int,
    val selectedForCurrentDetection: Boolean,
)

data class JpegSegmentEvidence(
    val markerName: String,
    val markerCode: String,
    val offset: Long,
    val totalLengthBytes: Long,
    val payloadLengthBytes: Int? = null,
    val classifications: List<String> = emptyList(),
    val prefixHex: String? = null,
    val prefixAscii: String? = null,
)

data class PostEoiEvidence(
    val lengthBytes: Long,
    val scannedBytes: Long,
    val prefixHex: String? = null,
    val prefixAscii: String? = null,
    val signatures: List<String> = emptyList(),
    val scanTruncated: Boolean = false,
)

data class JpegStructureEvidence(
    val isJpeg: Boolean = false,
    val scanComplete: Boolean = false,
    val bytesScanned: Long = 0L,
    val segmentCount: Int = 0,
    val omittedSegmentCount: Int = 0,
    val segments: List<JpegSegmentEvidence> = emptyList(),
    val eoiOffset: Long? = null,
    val bytesAfterEoi: Long? = null,
    val exifApp1Present: Boolean = false,
    val exifTiffHeaderPresent: Boolean = false,
    val standardXmpApp1Count: Int = 0,
    val extendedXmpApp1Present: Boolean = false,
    val postEoi: PostEoiEvidence? = null,
    val issue: String? = null,
)

enum class ProviderColumnState {
    PRESENT,
    NULL_VALUE,
    UNAVAILABLE,
    PERMISSION_DENIED,
    ERROR,
}

data class ProviderColumnEvidence(
    val columnName: String,
    val state: ProviderColumnState,
    /** A bounded technical summary. Identifiers and paths are never placed here. */
    val safeSummary: String? = null,
)

data class ProviderMetadataEvidence(
    val documentColumns: List<ProviderColumnEvidence> = emptyList(),
    val mediaStoreUriAvailable: Boolean = false,
    val mediaStoreColumns: List<ProviderColumnEvidence> = emptyList(),
    val providerXmpStatus: MotionPhotoStatus? = null,
    val providerXmpReason: MotionPhotoReason? = null,
    val providerXmpEvidence: MotionPhotoEvidence? = null,
)

enum class RelatedFileRelation {
    SAME_BASENAME,
    SIMILAR_BASENAME,
    HIDDEN_NEARBY,
    POSSIBLE_SIDECAR,
    POSSIBLE_VIDEO_PAIR,
}

data class RelatedFileEvidence(
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val relations: List<RelatedFileRelation>,
)

data class RelatedFileInvestigation(
    val scannedEntries: Int = 0,
    val scanLimitReached: Boolean = false,
    val files: List<RelatedFileEvidence> = emptyList(),
    val unavailableReason: String? = null,
)

enum class SamsungEvidenceLevel {
    NONE,
    OBSERVED,
    STRUCTURE_CONFIRMED,
    MOTION_METADATA_CONFIRMED,
    VIDEO_REFERENCE_CONFIRMED,
    VIDEO_STRUCTURE_CONFIRMED,
}

enum class SamsungInvestigationReason {
    SAMSUNG_MOTION_VIDEO_CONFIRMED,
    SAMSUNG_FORMAT_NOT_YET_IDENTIFIED,
    SEF_TRAILER_NOT_PRESENT,
    SEF_TRAILER_MALFORMED,
    SEF_TRAILER_READ_ERROR,
    SEF_STRUCTURE_DIAGNOSTIC_ONLY,
    SAMSUNG_MOTION_DATA_UNSUPPORTED,
    SAMSUNG_VIDEO_STRUCTURE_UNCONFIRMED,
    JPEG_STRUCTURE_UNAVAILABLE,
    UNSUPPORTED_PRIMARY_FORMAT,
}

enum class SamsungSefTrailerState {
    NOT_PRESENT,
    STRUCTURE_CONFIRMED,
    MALFORMED,
    READ_ERROR,
}

enum class SamsungMotionDataFormat {
    NOT_PRESENT,
    MPV2_REFERENCE,
    EMBEDDED_VIDEO,
    UNKNOWN,
}

data class SamsungSefEntryEvidence(
    val tagId: Int,
    val recognizedName: String?,
    val payloadOffset: Long,
    val payloadLength: Long,
)

data class SamsungPhotoEditorEvidence(
    val present: Boolean = false,
    val payloadOffset: Long? = null,
    val payloadLength: Long? = null,
    val structuredPayload: Boolean? = null,
    val motionRelatedKeys: List<String> = emptyList(),
)

data class SamsungVideoEvidence(
    val offset: Long? = null,
    val length: Long? = null,
    val boundsValid: Boolean = false,
    val signature: String? = null,
    val ftypPresent: Boolean = false,
    val moovPresent: Boolean = false,
    val mdatPresent: Boolean = false,
    val videoTrackConfirmed: Boolean = false,
    val knownVideoSampleEntries: List<String> = emptyList(),
    val inspectedBoxCount: Int = 0,
    val issue: String? = null,
)

data class SamsungMotionDataEvidence(
    val present: Boolean = false,
    val payloadOffset: Long? = null,
    val payloadLength: Long? = null,
    val prefix: String? = null,
    val format: SamsungMotionDataFormat = SamsungMotionDataFormat.NOT_PRESENT,
    val video: SamsungVideoEvidence = SamsungVideoEvidence(),
)

data class SamsungMotionVersionEvidence(
    val present: Boolean = false,
    val payloadOffset: Long? = null,
    val payloadLength: Long? = null,
    val safeSummary: String? = null,
)

data class SamsungSefTrailerEvidence(
    val state: SamsungSefTrailerState = SamsungSefTrailerState.NOT_PRESENT,
    val seftPresent: Boolean = false,
    val sefhPresent: Boolean = false,
    val footerOffset: Long? = null,
    val directoryOffset: Long? = null,
    val directoryVersion: Long? = null,
    val entryCount: Int? = null,
    val entries: List<SamsungSefEntryEvidence> = emptyList(),
    val photoEditor: SamsungPhotoEditorEvidence = SamsungPhotoEditorEvidence(),
    val motionData: SamsungMotionDataEvidence = SamsungMotionDataEvidence(),
    val motionVersion: SamsungMotionVersionEvidence = SamsungMotionVersionEvidence(),
    val issues: List<String> = emptyList(),
)

data class SamsungMotionInvestigation(
    val result: MotionPhotoStatus = MotionPhotoStatus.UNKNOWN,
    val reason: SamsungInvestigationReason =
        SamsungInvestigationReason.SAMSUNG_FORMAT_NOT_YET_IDENTIFIED,
    val evidenceLevel: SamsungEvidenceLevel = SamsungEvidenceLevel.NONE,
    val observations: List<String> = emptyList(),
    val sefTrailer: SamsungSefTrailerEvidence = SamsungSefTrailerEvidence(),
)

data class MotionPhotoDiagnostic(
    val documentUri: String,
    val displayName: String,
    val mimeType: String,
    val fileSizeBytes: Long?,
    val exifMake: String?,
    val exifModel: String?,
    val exifSoftware: String?,
    val xmpSources: List<MotionXmpSourceInfo>,
    val currentStatus: MotionPhotoStatus,
    val currentReason: MotionPhotoReason,
    val currentEvidence: MotionPhotoEvidence,
    val alternateJpegApp1Status: MotionPhotoStatus? = null,
    val alternateJpegApp1Reason: MotionPhotoReason? = null,
    val alternateJpegApp1Evidence: MotionPhotoEvidence? = null,
    val boundedTailScanBytes: Long = 0L,
    val tailIsobmffOffset: Long? = null,
    val exifInterfaceReadable: Boolean = true,
    val jpegStructure: JpegStructureEvidence = JpegStructureEvidence(),
    val providerMetadata: ProviderMetadataEvidence = ProviderMetadataEvidence(),
    val relatedFiles: RelatedFileInvestigation = RelatedFileInvestigation(),
    val samsungInvestigation: SamsungMotionInvestigation = SamsungMotionInvestigation(),
    val notes: List<String> = emptyList(),
)

enum class DeviceOrigin {
    CURRENT_DEVICE,
    OTHER_DEVICE,
    UNKNOWN,
}

enum class FileAnalysisIssue {
    SECURITY,
    IO,
    MALFORMED_METADATA,
    UNSUPPORTED,
}

data class PhotoMetadata(
    val documentId: String,
    val documentUri: String,
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
    val width: Int? = null,
    val height: Int? = null,
    val exifMake: String? = null,
    val exifModel: String? = null,
    val exifSoftware: String? = null,
    val capturedAt: String? = null,
    val deviceOrigin: DeviceOrigin = DeviceOrigin.UNKNOWN,
    val motionPhotoStatus: MotionPhotoStatus = MotionPhotoStatus.UNKNOWN,
    val motionPhotoReason: MotionPhotoReason = MotionPhotoReason.NOT_ANALYZED,
    val estimatedStillBytes: Long? = null,
    val estimatedMotionBytes: Long? = null,
    val analysisIssue: FileAnalysisIssue? = null,
)

data class SkipSummary(
    val malformedDocumentRows: Int = 0,
    val skippedDirectories: Int = 0,
    val securityFailures: Int = 0,
    val ioFailures: Int = 0,
    val malformedMetadataFiles: Int = 0,
) {
    val total: Int
        get() = malformedDocumentRows + skippedDirectories + securityFailures + ioFailures +
            malformedMetadataFiles
}

data class FolderInspection(
    val folderName: String,
    val photos: List<PhotoMetadata>,
    val skipped: SkipSummary = SkipSummary(),
    val analyzedAtMillis: Long = 0L,
)

data class DuplicateCandidateGroup(
    val files: List<PhotoMetadata>,
)

data class DuplicateCandidates(
    val filenameCandidates: List<DuplicateCandidateGroup> = emptyList(),
    val exactSizeCandidates: List<DuplicateCandidateGroup> = emptyList(),
    val highConfidenceCandidates: List<DuplicateCandidateGroup> = emptyList(),
)

data class AnalysisSnapshot(
    val inspection: FolderInspection,
    val duplicates: DuplicateCandidates,
    val motionSummary: MotionPhotoSummary,
    val defaultCompressionCandidateCount: Int,
    val totalFileBytes: Long,
    val defaultCompressionCandidateBytes: Long,
)

data class MotionPhotoSummary(
    val count: Int,
    val unknownCount: Int,
    val notMotionCount: Int,
    val totalFileBytes: Long,
    val estimatedMotionBytes: Long,
)

enum class AnalysisPhase {
    LOADING_CACHE,
    DISCOVERING,
    ANALYZING_CONTENT,
    CLASSIFYING,
    SAVING_CACHE,
}

data class AnalysisProgress(
    val phase: AnalysisPhase,
    val completed: Int = 0,
    val total: Int? = null,
    val discoveredPhotos: Int = 0,
    val skipped: Int = 0,
    val reusedPhotos: Int = 0,
    val deepAnalyzedPhotos: Int = 0,
)

data class DeviceIdentity(
    val manufacturer: String,
    val model: String,
)
