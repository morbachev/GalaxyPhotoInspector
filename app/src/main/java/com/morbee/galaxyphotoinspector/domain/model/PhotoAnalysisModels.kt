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
    val capturedAt: String? = null,
    val deviceOrigin: DeviceOrigin = DeviceOrigin.UNKNOWN,
    val motionPhotoStatus: MotionPhotoStatus = MotionPhotoStatus.UNKNOWN,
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
)

data class MotionPhotoSummary(
    val count: Int,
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
