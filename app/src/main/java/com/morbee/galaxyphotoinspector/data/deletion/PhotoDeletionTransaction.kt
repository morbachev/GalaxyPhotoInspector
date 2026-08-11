package com.morbee.galaxyphotoinspector.data.deletion

import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import java.util.Collections
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Immutable copy of the fields the user saw when selecting a deletion target. */
data class DeletionPhotoSnapshot(
    val documentId: String,
    val documentUri: String,
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
)

/**
 * Immutable selection captured before deletion preparation starts.
 * The token and generation bind every later stage to this exact selection.
 */
class DeletionSelectionSnapshot internal constructor(
    val token: Long,
    val selectionGeneration: Long,
    val selectedTreeUri: String,
    photos: List<DeletionPhotoSnapshot>,
) {
    val photos: List<DeletionPhotoSnapshot> = photos.immutableCopy()

    override fun equals(other: Any?): Boolean = other is DeletionSelectionSnapshot &&
        token == other.token &&
        selectionGeneration == other.selectionGeneration &&
        selectedTreeUri == other.selectedTreeUri &&
        photos == other.photos

    override fun hashCode(): Int {
        var result = token.hashCode()
        result = 31 * result + selectionGeneration.hashCode()
        result = 31 * result + selectedTreeUri.hashCode()
        result = 31 * result + photos.hashCode()
        return result
    }
}

data class CurrentPhotoIdentity(
    val documentId: String,
    val documentUri: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
    val mediaUri: String,
    val mediaStoreVolume: String,
    val mediaStoreId: Long,
)

fun interface CurrentPhotoIdentitySource {
    suspend fun readCurrent(
        selectedTreeUri: String,
        snapshot: DeletionPhotoSnapshot,
    ): CurrentPhotoIdentity?
}

sealed interface DeletionPreparationResult {
    data class Ready(val prepared: PreparedPhotoDeletion) : DeletionPreparationResult
    data object StaleOrUnverifiable : DeletionPreparationResult
}

sealed interface DeletionFinalizationResult {
    data class Ready(val finalized: FinalizedPhotoDeletion) : DeletionFinalizationResult
    data object StaleOrUnverifiable : DeletionFinalizationResult
}

fun interface PhotoDeletionPreparer {
    suspend fun prepare(selection: DeletionSelectionSnapshot): DeletionPreparationResult
}

class PreparedPhotoDeletion internal constructor(
    val selection: DeletionSelectionSnapshot,
    verifiedTargets: List<CurrentPhotoIdentity>,
) {
    internal val verifiedTargets: List<CurrentPhotoIdentity> = verifiedTargets.immutableCopy()
    val selectedCount: Int = selection.photos.size
    val photos: List<DeletionPhotoSnapshot> = selection.photos
}

class FinalizedPhotoDeletion internal constructor(
    val selection: DeletionSelectionSnapshot,
    verifiedTargets: List<CurrentPhotoIdentity>,
) {
    internal val verifiedTargets: List<CurrentPhotoIdentity> = verifiedTargets.immutableCopy()
    internal val mediaUris: List<String> =
        this.verifiedTargets.map(CurrentPhotoIdentity::mediaUri).immutableCopy()
}

/** Created by GalleryViewModel only after the active token and generation were rechecked. */
class DeletionRequestAuthorization internal constructor(
    internal val token: Long,
    internal val selectionGeneration: Long,
    mediaUris: List<String>,
) {
    internal val mediaUris: List<String> = mediaUris.immutableCopy()
}

/**
 * Pure fail-closed validator used for both preparation and the final check immediately before the
 * Android OS request. Every selected item must match; there is no partial-success result.
 */
class PhotoDeletionTransactionValidator(
    private val currentPhotoIdentitySource: CurrentPhotoIdentitySource,
) {
    suspend fun prepare(selection: DeletionSelectionSnapshot): DeletionPreparationResult {
        if (!selection.isStructurallyValid()) return DeletionPreparationResult.StaleOrUnverifiable
        val current = verifyAll(selection) ?: return DeletionPreparationResult.StaleOrUnverifiable
        return DeletionPreparationResult.Ready(
            PreparedPhotoDeletion(selection, current)
        )
    }

    suspend fun finalize(prepared: PreparedPhotoDeletion): DeletionFinalizationResult {
        val current = verifyAll(prepared.selection)
            ?: return DeletionFinalizationResult.StaleOrUnverifiable
        if (current != prepared.verifiedTargets) {
            return DeletionFinalizationResult.StaleOrUnverifiable
        }
        return DeletionFinalizationResult.Ready(
            FinalizedPhotoDeletion(prepared.selection, current)
        )
    }

    private suspend fun verifyAll(
        selection: DeletionSelectionSnapshot,
    ): List<CurrentPhotoIdentity>? {
        val identities = ArrayList<CurrentPhotoIdentity>(selection.photos.size)
        val documentIds = HashSet<String>(selection.photos.size)
        val documentUris = HashSet<String>(selection.photos.size)
        val mediaUris = HashSet<String>(selection.photos.size)
        selection.photos.forEachIndexed { index, snapshot ->
            if (index % CANCELLATION_CHECK_INTERVAL == 0) {
                currentCoroutineContext().ensureActive()
            }
            if (!documentIds.add(snapshot.documentId) || !documentUris.add(snapshot.documentUri)) {
                return null
            }
            val current = currentPhotoIdentitySource.readCurrent(
                selection.selectedTreeUri,
                snapshot,
            ) ?: return null
            if (!snapshot.matches(current) || !mediaUris.add(current.mediaUri)) return null
            identities += current
        }
        currentCoroutineContext().ensureActive()
        return identities
    }
}

internal fun PhotoMetadata.toDeletionSnapshot() = DeletionPhotoSnapshot(
    documentId = documentId,
    documentUri = documentUri,
    displayName = displayName,
    relativePath = relativePath,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    lastModifiedMillis = lastModifiedMillis,
)

private fun DeletionSelectionSnapshot.isStructurallyValid(): Boolean =
    token > 0L &&
        selectionGeneration > 0L &&
        selectedTreeUri.isNotBlank() &&
        photos.isNotEmpty() &&
        photos.size <= MAX_DELETE_REQUEST_ITEMS

private fun DeletionPhotoSnapshot.matches(current: CurrentPhotoIdentity): Boolean {
    val knownSize = sizeBytes ?: return false
    val knownLastModified = lastModifiedMillis?.takeIf { it > 0L } ?: return false
    val currentSize = current.sizeBytes ?: return false
    val currentLastModified = current.lastModifiedMillis?.takeIf { it > 0L } ?: return false
    return documentId.isNotBlank() &&
        documentUri.isNotBlank() &&
        displayName.isNotBlank() &&
        mimeType.startsWith("image/", ignoreCase = true) &&
        documentId == current.documentId &&
        documentUri == current.documentUri &&
        displayName == current.displayName &&
        mimeType == current.mimeType &&
        knownSize == currentSize &&
        knownLastModified == currentLastModified &&
        current.mediaUri.isNotBlank() &&
        current.mediaStoreVolume.isNotBlank() &&
        current.mediaStoreId >= 0L
}

private const val CANCELLATION_CHECK_INTERVAL = 32

private fun <T> List<T>.immutableCopy(): List<T> =
    Collections.unmodifiableList(ArrayList(this))
