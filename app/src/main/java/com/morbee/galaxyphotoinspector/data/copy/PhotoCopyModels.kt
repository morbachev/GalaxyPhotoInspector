package com.morbee.galaxyphotoinspector.data.copy

import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import java.util.Collections

enum class PhotoCopyCategory {
    MOTION_PHOTO,
    COMPRESSION_CANDIDATE,
    SELECTED_PHOTOS,
}

data class CompressionCopyCriteria(
    val includeOtherDevice: Boolean,
    val includeUnknownDevice: Boolean,
    val minimumSizeBytes: Long,
)

data class CopyDestinationAccess(
    val tree: TreeReference,
    val documentId: String,
    val displayName: String? = null,
)

interface CopyDestinationStore {
    fun current(): CopyDestinationAccess?

    fun persist(access: CopyDestinationAccess)

    fun clear()
}

enum class CopyTreeRelation {
    DISJOINT,
    SAME,
    SOURCE_CONTAINS_DESTINATION,
    DESTINATION_CONTAINS_SOURCE,
    UNKNOWN,
}

fun interface CopyTreeRelationValidator {
    suspend fun validate(
        sourceTreeUri: String,
        sourceTreeDocumentId: String,
        destination: CopyDestinationAccess,
    ): CopyTreeRelation
}

data class CopyPhotoSnapshot(
    val documentId: String,
    val documentUri: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
)

class PhotoCopyPlan internal constructor(
    val token: Long,
    val category: PhotoCopyCategory,
    val sourceTreeUri: String,
    val sourceTreeDocumentId: String,
    val destination: CopyDestinationAccess,
    photos: List<CopyPhotoSnapshot>,
) {
    val photos: List<CopyPhotoSnapshot> = photos.immutableCopy()
    val totalBytes: Long = this.photos.sumOf { it.sizeBytes ?: 0L }
}

data class CurrentCopySource(
    val documentId: String,
    val documentUri: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
)

data class DestinationEntry(
    val documentId: String,
    val documentUri: String,
    val displayName: String,
)

internal data class CreatedDestinationDocument(
    val treeUri: String,
    val treeDocumentId: String,
    val documentId: String,
    val documentUri: String,
    val displayName: String,
)

data class CopyTransferDigest(
    val bytesCopied: Long,
    val sha256: String,
)

data class DestinationVerification(
    val sizeBytes: Long,
    val sha256: String,
)

/** Cryptographic receipt binding the copied source bytes to the verified destination bytes. */
data class VerifiedCopyReceipt(
    val source: CopyPhotoSnapshot,
    val sourceSha256: String,
    val destinationSha256: String,
)

enum class CopyIssueKind {
    SOURCE_DESTINATION_RELATION_UNSAFE,
    SOURCE_CHANGED,
    SOURCE_READ_FAILED,
    DESTINATION_LIST_FAILED,
    DESTINATION_CREATE_FAILED,
    DESTINATION_WRITE_FAILED,
    NAME_COLLISION_EXHAUSTED,
    SIZE_MISMATCH,
    HASH_MISMATCH,
    VERIFICATION_FAILED,
    INCOMPLETE_CLEANUP_FAILED,
}

data class CopyIssue(
    val displayName: String,
    val kind: CopyIssueKind,
)

data class PhotoCopyProgress(
    val total: Int,
    val completed: Int,
    val succeeded: Int,
    val failed: Int,
    val skipped: Int,
)

data class PhotoCopyResult(
    val category: PhotoCopyCategory,
    val destinationName: String?,
    val total: Int,
    val succeeded: Int,
    val failed: Int,
    val skipped: Int,
    val collisionRenamed: Int,
    val cancelled: Boolean,
    val issues: List<CopyIssue>,
    val omittedIssueCount: Int,
    /** Exact immutable source snapshots whose destination copies passed size and SHA-256 checks. */
    val successfulSourcePhotos: List<CopyPhotoSnapshot> = emptyList(),
    /** Required by Move before a copied source may become an OS deletion candidate. */
    val verifiedCopyReceipts: List<VerifiedCopyReceipt> = emptyList(),
)

fun interface PhotoCopyExecutor {
    suspend fun execute(
        plan: PhotoCopyPlan,
        onProgress: (PhotoCopyProgress) -> Unit,
    ): PhotoCopyResult
}

internal fun PhotoMetadata.toCopySnapshot() = CopyPhotoSnapshot(
    documentId = documentId,
    documentUri = documentUri,
    displayName = displayName,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    lastModifiedMillis = lastModifiedMillis,
)

internal fun newPhotoCopyPlan(
    token: Long,
    category: PhotoCopyCategory,
    sourceTreeUri: String,
    sourceTreeDocumentId: String,
    destination: CopyDestinationAccess,
    photos: List<PhotoMetadata>,
): PhotoCopyPlan = PhotoCopyPlan(
    token = token,
    category = category,
    sourceTreeUri = sourceTreeUri,
    sourceTreeDocumentId = sourceTreeDocumentId,
    destination = destination,
    photos = photos.map(PhotoMetadata::toCopySnapshot),
)

private fun <T> List<T>.immutableCopy(): List<T> =
    Collections.unmodifiableList(ArrayList(this))

internal const val MAX_COPY_ISSUES_RETAINED = 100
