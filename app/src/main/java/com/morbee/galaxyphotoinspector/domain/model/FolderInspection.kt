package com.morbee.galaxyphotoinspector.domain.model

@JvmInline
value class TreeReference(val value: String)

data class PhotoMetadata(
    val documentId: String,
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
)

data class FolderInspection(
    val folderName: String,
    val photos: List<PhotoMetadata>,
)

data class DuplicateCandidateGroup(
    val files: List<PhotoMetadata>,
)

data class DuplicateCandidates(
    val filenameCandidates: List<DuplicateCandidateGroup> = emptyList(),
    val exactSizeCandidates: List<DuplicateCandidateGroup> = emptyList(),
    val highConfidenceCandidates: List<DuplicateCandidateGroup> = emptyList(),
)
