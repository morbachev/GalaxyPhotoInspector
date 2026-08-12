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
    val width: Int? = null,
    val height: Int? = null,
    /** Present only for Move: SHA-256 of the source bytes whose copy was verified. */
    val expectedSourceSha256: String? = null,
)

/** Immutable selection captured before deletion preparation starts. */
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
    val mediaStoreModifiedSeconds: Long = 0L,
    val mediaStoreWidth: Int? = null,
    val mediaStoreHeight: Int? = null,
    val mediaStoreGenerationModified: Long? = null,
    val digestStatus: DigestRevalidationStatus = DigestRevalidationStatus.NOT_REQUIRED,
    val resolutionStrategy: MediaStoreResolutionStrategy =
        MediaStoreResolutionStrategy.DIRECT_DOCUMENT_CONVERSION,
)

data class DeletionResolutionSummary(
    val selectedCount: Int,
    val resolvedCount: Int,
    val unresolvedByStatus: Map<MediaStoreResolutionStatus, Int>,
    val strategyCounts: Map<MediaStoreResolutionStrategy, Int>,
    val digestMatchedCount: Int,
    val candidateVolumes: Set<String>,
    val matchingKeys: Set<String>,
) {
    val unresolvedCount: Int get() = selectedCount - resolvedCount
}

sealed interface DeletionPreparationResult {
    data class Ready(val prepared: PreparedPhotoDeletion) : DeletionPreparationResult
    data class NoResolvableItems(val summary: DeletionResolutionSummary) : DeletionPreparationResult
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
    /** The exact user selection. Used to bind token/generation and show partial resolution. */
    val originalSelection: DeletionSelectionSnapshot,
    /** Immutable subset that was resolved before the in-app confirmation is displayed. */
    val selection: DeletionSelectionSnapshot,
    verifiedTargets: List<CurrentPhotoIdentity>,
    val resolutionSummary: DeletionResolutionSummary,
) {
    internal val verifiedTargets: List<CurrentPhotoIdentity> = verifiedTargets.immutableCopy()
    val selectedCount: Int = originalSelection.photos.size
    val resolvedCount: Int = selection.photos.size
    val unresolvedCount: Int = selectedCount - resolvedCount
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
 * Preparation uses policy B: safely resolved items form an immutable subset and unresolved items
 * remain untouched. Finalization is all-or-nothing for that displayed subset.
 */
class PhotoDeletionTransactionValidator(
    private val resolver: MediaStoreDeleteUriResolver,
) {
    suspend fun prepare(selection: DeletionSelectionSnapshot): DeletionPreparationResult {
        if (!selection.isStructurallyValid()) return DeletionPreparationResult.StaleOrUnverifiable
        val verified = ArrayList<CurrentPhotoIdentity>(selection.photos.size)
        val resolvedPhotos = ArrayList<DeletionPhotoSnapshot>(selection.photos.size)
        val unresolved = linkedMapOf<MediaStoreResolutionStatus, Int>()
        val strategies = linkedMapOf<MediaStoreResolutionStrategy, Int>()
        val documentIds = HashSet<String>(selection.photos.size)
        val documentUris = HashSet<String>(selection.photos.size)
        val mediaUris = HashSet<String>(selection.photos.size)
        var digestMatched = 0
        val candidateVolumes = linkedSetOf<String>()
        val matchingKeys = linkedSetOf<String>()
        selection.photos.forEachIndexed { index, snapshot ->
            if (index % CANCELLATION_CHECK_INTERVAL == 0) {
                currentCoroutineContext().ensureActive()
            }
            if (!documentIds.add(snapshot.documentId) || !documentUris.add(snapshot.documentUri)) {
                return DeletionPreparationResult.StaleOrUnverifiable
            }
            when (val resolution = resolver.resolve(selection.selectedTreeUri, snapshot)) {
                is MediaStoreDeleteUriResolution.Unresolved -> {
                    resolution.diagnostic.candidateVolume?.let(candidateVolumes::add)
                    matchingKeys += resolution.diagnostic.matchingKeys
                    if (resolution.diagnostic.strategy != MediaStoreResolutionStrategy.NONE) {
                        strategies.increment(resolution.diagnostic.strategy)
                    }
                    unresolved.increment(resolution.diagnostic.status)
                }
                is MediaStoreDeleteUriResolution.Resolved -> {
                    resolution.diagnostic.candidateVolume?.let(candidateVolumes::add)
                    matchingKeys += resolution.diagnostic.matchingKeys
                    val current = resolution.identity
                    if (!snapshot.matches(current) || !mediaUris.add(current.mediaUri)) {
                        unresolved.increment(MediaStoreResolutionStatus.STALE_METADATA)
                    } else {
                        resolvedPhotos += snapshot
                        verified += current
                        strategies.increment(resolution.diagnostic.strategy)
                        if (resolution.diagnostic.digestStatus ==
                            DigestRevalidationStatus.MATCHED
                        ) digestMatched++
                    }
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val summary = DeletionResolutionSummary(
            selectedCount = selection.photos.size,
            resolvedCount = resolvedPhotos.size,
            unresolvedByStatus = unresolved.toImmutableMap(),
            strategyCounts = strategies.toImmutableMap(),
            digestMatchedCount = digestMatched,
            candidateVolumes = Collections.unmodifiableSet(candidateVolumes),
            matchingKeys = Collections.unmodifiableSet(matchingKeys),
        )
        if (resolvedPhotos.isEmpty()) return DeletionPreparationResult.NoResolvableItems(summary)
        val resolvedSelection = DeletionSelectionSnapshot(
            token = selection.token,
            selectionGeneration = selection.selectionGeneration,
            selectedTreeUri = selection.selectedTreeUri,
            photos = resolvedPhotos,
        )
        return DeletionPreparationResult.Ready(
            PreparedPhotoDeletion(selection, resolvedSelection, verified, summary)
        )
    }

    suspend fun finalize(prepared: PreparedPhotoDeletion): DeletionFinalizationResult {
        if (!prepared.selection.isStructurallyValid()) {
            return DeletionFinalizationResult.StaleOrUnverifiable
        }
        val current = ArrayList<CurrentPhotoIdentity>(prepared.selection.photos.size)
        val mediaUris = HashSet<String>(prepared.selection.photos.size)
        prepared.selection.photos.forEachIndexed { index, snapshot ->
            if (index % CANCELLATION_CHECK_INTERVAL == 0) {
                currentCoroutineContext().ensureActive()
            }
            val resolution = resolver.resolve(prepared.selection.selectedTreeUri, snapshot)
                as? MediaStoreDeleteUriResolution.Resolved
                ?: return DeletionFinalizationResult.StaleOrUnverifiable
            if (!snapshot.matches(resolution.identity) ||
                !mediaUris.add(resolution.identity.mediaUri)
            ) return DeletionFinalizationResult.StaleOrUnverifiable
            current += resolution.identity
        }
        currentCoroutineContext().ensureActive()
        if (current != prepared.verifiedTargets) {
            return DeletionFinalizationResult.StaleOrUnverifiable
        }
        return DeletionFinalizationResult.Ready(
            FinalizedPhotoDeletion(prepared.selection, current)
        )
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
    width = width,
    height = height,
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
        mimeType.equals(current.mimeType, ignoreCase = true) &&
        knownSize == currentSize &&
        knownLastModified == currentLastModified &&
        current.mediaUri.startsWith("content://media/") &&
        current.mediaStoreVolume.isNotBlank() &&
        current.mediaStoreId >= 0L &&
        (expectedSourceSha256 == null ||
            current.digestStatus == DigestRevalidationStatus.MATCHED)
}

private fun <K> MutableMap<K, Int>.increment(key: K) {
    this[key] = (this[key] ?: 0) + 1
}

private fun <K, V> Map<K, V>.toImmutableMap(): Map<K, V> =
    Collections.unmodifiableMap(LinkedHashMap(this))

private const val CANCELLATION_CHECK_INTERVAL = 32

private fun <T> List<T>.immutableCopy(): List<T> =
    Collections.unmodifiableList(ArrayList(this))
