package com.morbee.galaxyphotoinspector.data.move

import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationAccess
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyCategory
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyPlan
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyResult
import com.morbee.galaxyphotoinspector.data.copy.newPhotoCopyPlan
import com.morbee.galaxyphotoinspector.data.deletion.DeletionPhotoSnapshot
import com.morbee.galaxyphotoinspector.data.deletion.DeletionSelectionSnapshot
import com.morbee.galaxyphotoinspector.data.deletion.MAX_DELETE_REQUEST_ITEMS
import com.morbee.galaxyphotoinspector.data.deletion.toDeletionSnapshot
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import java.util.Collections

/** Immutable selection binding the copy and later OS-confirmed source deletion stages. */
class PhotoMovePlan internal constructor(
    val token: Long,
    val selectionGeneration: Long,
    val copyPlan: PhotoCopyPlan,
    deletionPhotos: List<DeletionPhotoSnapshot>,
) {
    val deletionPhotos: List<DeletionPhotoSnapshot> = deletionPhotos.immutableCopy()
    val totalBytes: Long = copyPlan.totalBytes
}

enum class PhotoMoveOutcome {
    COMPLETED,
    PARTIALLY_COMPLETED,
    COPIES_CREATED_ORIGINALS_RETAINED,
    COPY_CANCELLED,
    COPY_FAILED,
}

data class PhotoMoveResult(
    val copyResult: PhotoCopyResult,
    val outcome: PhotoMoveOutcome,
    val deletionCandidateCount: Int,
) {
    val retainedSourceCount: Int
        get() = (copyResult.succeeded - deletionCandidateCount).coerceAtLeast(0)
}

internal fun newPhotoMovePlan(
    token: Long,
    selectionGeneration: Long,
    copyToken: Long,
    category: PhotoCopyCategory,
    sourceTreeUri: String,
    sourceTreeDocumentId: String,
    destination: CopyDestinationAccess,
    photos: List<PhotoMetadata>,
): PhotoMovePlan = PhotoMovePlan(
    token = token,
    selectionGeneration = selectionGeneration,
    copyPlan = newPhotoCopyPlan(
        token = copyToken,
        category = category,
        sourceTreeUri = sourceTreeUri,
        sourceTreeDocumentId = sourceTreeDocumentId,
        destination = destination,
        photos = photos,
    ),
    deletionPhotos = photos.map(PhotoMetadata::toDeletionSnapshot),
)

internal fun PhotoMovePlan.deletionSelectionFor(
    copyResult: PhotoCopyResult,
    deletionToken: Long,
    currentSelectionGeneration: Long,
): DeletionSelectionSnapshot? {
    if (token <= 0L || deletionToken <= 0L || selectionGeneration <= 0L ||
        selectionGeneration != currentSelectionGeneration || copyResult.cancelled ||
        copyResult.succeeded <= 0 ||
        copyResult.succeeded != copyResult.successfulSourcePhotos.size ||
        copyResult.succeeded != copyResult.verifiedCopyReceipts.size ||
        copyPlan.photos.size != deletionPhotos.size ||
        copyResult.successfulSourcePhotos.size > MAX_DELETE_REQUEST_ITEMS
    ) return null

    val copyPlanById = copyPlan.photos.associateBy { it.documentId }
    val deletionById = deletionPhotos.associateBy { it.documentId }
    if (copyPlanById.size != copyPlan.photos.size || deletionById.size != deletionPhotos.size) {
        return null
    }
    val successfulIds = HashSet<String>(copyResult.successfulSourcePhotos.size)
    val successfulDeletion = ArrayList<DeletionPhotoSnapshot>(
        copyResult.successfulSourcePhotos.size
    )
    copyResult.verifiedCopyReceipts.forEach { receipt ->
        val copied = receipt.source
        if (receipt.sourceSha256.length != SHA_256_HEX_LENGTH ||
            !receipt.sourceSha256.equals(receipt.destinationSha256, ignoreCase = true)
        ) return null
        if (!successfulIds.add(copied.documentId) || copyPlanById[copied.documentId] != copied) {
            return null
        }
        successfulDeletion += (deletionById[copied.documentId] ?: return null).copy(
            expectedSourceSha256 = receipt.sourceSha256.lowercase(),
        )
    }
    return DeletionSelectionSnapshot(
        token = deletionToken,
        selectionGeneration = selectionGeneration,
        selectedTreeUri = copyPlan.sourceTreeUri,
        photos = successfulDeletion,
    )
}

private fun <T> List<T>.immutableCopy(): List<T> =
    Collections.unmodifiableList(ArrayList(this))

private const val SHA_256_HEX_LENGTH = 64
