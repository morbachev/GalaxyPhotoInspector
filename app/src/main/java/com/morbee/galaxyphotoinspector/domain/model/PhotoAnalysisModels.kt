package com.morbee.galaxyphotoinspector.domain.model

@JvmInline
value class TreeReference(val value: String)

data class FolderAccess(
    val tree: TreeReference,
    val canWrite: Boolean,
    val displayName: String? = null,
)

enum class MotionPhotoStatus {
    MOTION,
    NOT_MOTION,
    UNKNOWN,
}

enum class MotionPhotoReason {
    CONFIRMED_FORMAT_1,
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
)

data class DeviceIdentity(
    val manufacturer: String,
    val model: String,
)
