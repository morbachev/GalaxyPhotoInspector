package com.morbee.galaxyphotoinspector.data.deletion

import java.util.Collections
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Result of mapping one current SAF document to an exact MediaStore image row. */
enum class MediaStoreResolutionStatus {
    RESOLVED,
    NOT_FOUND,
    AMBIGUOUS,
    PROVIDER_ERROR,
    STALE_METADATA,
    UNSUPPORTED_SOURCE,
}

enum class MediaStoreResolutionStrategy {
    DIRECT_DOCUMENT_CONVERSION,
    COMPOUND_METADATA_QUERY,
    NONE,
}

enum class DigestRevalidationStatus {
    NOT_REQUIRED,
    MATCHED,
    MISMATCH,
    READ_FAILED,
}

data class MediaStoreResolutionDiagnostic(
    val status: MediaStoreResolutionStatus,
    val strategy: MediaStoreResolutionStrategy,
    val matchedRowCount: Int,
    val candidateVolume: String?,
    val matchingKeys: Set<String>,
    val digestStatus: DigestRevalidationStatus,
)

sealed interface MediaStoreDeleteUriResolution {
    val diagnostic: MediaStoreResolutionDiagnostic

    data class Resolved(
        val identity: CurrentPhotoIdentity,
        override val diagnostic: MediaStoreResolutionDiagnostic,
    ) : MediaStoreDeleteUriResolution

    data class Unresolved(
        override val diagnostic: MediaStoreResolutionDiagnostic,
    ) : MediaStoreDeleteUriResolution
}

fun interface MediaStoreDeleteUriResolver {
    suspend fun resolve(
        selectedTreeUri: String,
        snapshot: DeletionPhotoSnapshot,
    ): MediaStoreDeleteUriResolution
}

internal data class CurrentDocumentRecord(
    val documentId: String,
    val documentUri: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
    val volumeName: String,
    val mediaRelativePath: String,
)

internal data class MediaStoreRow(
    val mediaUri: String,
    val id: Long,
    val volumeName: String,
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dateModifiedSeconds: Long,
    val width: Int?,
    val height: Int?,
    val generationModified: Long?,
)

internal sealed interface DocumentLookup {
    data class Found(val document: CurrentDocumentRecord) : DocumentLookup
    data object NotFound : DocumentLookup
    data object ProviderError : DocumentLookup
    data object Stale : DocumentLookup
    data object Unsupported : DocumentLookup
}

internal sealed interface MediaRowsLookup {
    data class Found(val rows: List<MediaStoreRow>) : MediaRowsLookup
    data object NotAvailable : MediaRowsLookup
    data object ProviderError : MediaRowsLookup
}

internal interface MediaStoreDeleteUriGateway {
    suspend fun readCurrentDocument(
        selectedTreeUri: String,
        snapshot: DeletionPhotoSnapshot,
    ): DocumentLookup

    suspend fun directRows(document: CurrentDocumentRecord): MediaRowsLookup

    suspend fun compoundRows(document: CurrentDocumentRecord): MediaRowsLookup

    suspend fun sha256(documentUri: String): String?
}

/**
 * Provider-independent fail-closed resolver. A direct platform conversion is preferred. A
 * fallback query is accepted only when the full compound identity produces exactly one row.
 */
internal class DefaultMediaStoreDeleteUriResolver(
    private val gateway: MediaStoreDeleteUriGateway,
) : MediaStoreDeleteUriResolver {
    override suspend fun resolve(
        selectedTreeUri: String,
        snapshot: DeletionPhotoSnapshot,
    ): MediaStoreDeleteUriResolution {
        currentCoroutineContext().ensureActive()
        val document = when (val lookup = gateway.readCurrentDocument(selectedTreeUri, snapshot)) {
            is DocumentLookup.Found -> lookup.document
            DocumentLookup.NotFound -> return unresolved(MediaStoreResolutionStatus.NOT_FOUND)
            DocumentLookup.ProviderError ->
                return unresolved(MediaStoreResolutionStatus.PROVIDER_ERROR)
            DocumentLookup.Stale -> return unresolved(MediaStoreResolutionStatus.STALE_METADATA)
            DocumentLookup.Unsupported ->
                return unresolved(MediaStoreResolutionStatus.UNSUPPORTED_SOURCE)
        }
        val digestStatus = validateDigest(snapshot, document)
        if (digestStatus == DigestRevalidationStatus.MISMATCH) {
            return unresolved(
                status = MediaStoreResolutionStatus.STALE_METADATA,
                volume = document.volumeName,
                digestStatus = digestStatus,
            )
        }
        if (digestStatus == DigestRevalidationStatus.READ_FAILED) {
            return unresolved(
                status = MediaStoreResolutionStatus.PROVIDER_ERROR,
                volume = document.volumeName,
                digestStatus = digestStatus,
            )
        }

        when (val direct = gateway.directRows(document)) {
            is MediaRowsLookup.Found -> return select(
                snapshot = snapshot,
                document = document,
                rows = direct.rows,
                strategy = MediaStoreResolutionStrategy.DIRECT_DOCUMENT_CONVERSION,
                digestStatus = digestStatus,
            )
            MediaRowsLookup.ProviderError -> return unresolved(
                MediaStoreResolutionStatus.PROVIDER_ERROR,
                document.volumeName,
                digestStatus,
                MediaStoreResolutionStrategy.DIRECT_DOCUMENT_CONVERSION,
            )
            MediaRowsLookup.NotAvailable -> Unit
        }
        currentCoroutineContext().ensureActive()
        return when (val fallback = gateway.compoundRows(document)) {
            is MediaRowsLookup.Found -> select(
                snapshot = snapshot,
                document = document,
                rows = fallback.rows,
                strategy = MediaStoreResolutionStrategy.COMPOUND_METADATA_QUERY,
                digestStatus = digestStatus,
            )
            MediaRowsLookup.NotAvailable -> unresolved(
                MediaStoreResolutionStatus.NOT_FOUND,
                document.volumeName,
                digestStatus,
                MediaStoreResolutionStrategy.COMPOUND_METADATA_QUERY,
            )
            MediaRowsLookup.ProviderError -> unresolved(
                MediaStoreResolutionStatus.PROVIDER_ERROR,
                document.volumeName,
                digestStatus,
                MediaStoreResolutionStrategy.COMPOUND_METADATA_QUERY,
            )
        }
    }

    private suspend fun validateDigest(
        snapshot: DeletionPhotoSnapshot,
        document: CurrentDocumentRecord,
    ): DigestRevalidationStatus {
        val expected = snapshot.expectedSourceSha256 ?: return DigestRevalidationStatus.NOT_REQUIRED
        val current = gateway.sha256(document.documentUri)
            ?: return DigestRevalidationStatus.READ_FAILED
        return if (expected.equals(current, ignoreCase = true)) {
            DigestRevalidationStatus.MATCHED
        } else {
            DigestRevalidationStatus.MISMATCH
        }
    }

    private fun select(
        snapshot: DeletionPhotoSnapshot,
        document: CurrentDocumentRecord,
        rows: List<MediaStoreRow>,
        strategy: MediaStoreResolutionStrategy,
        digestStatus: DigestRevalidationStatus,
    ): MediaStoreDeleteUriResolution {
        val matches = rows.filter { it.matches(snapshot, document) }
        val status = when {
            rows.isNotEmpty() && matches.isEmpty() -> MediaStoreResolutionStatus.STALE_METADATA
            matches.isEmpty() -> MediaStoreResolutionStatus.NOT_FOUND
            matches.size > 1 -> MediaStoreResolutionStatus.AMBIGUOUS
            else -> MediaStoreResolutionStatus.RESOLVED
        }
        val diagnostic = diagnostic(
            status = status,
            strategy = strategy,
            matchedRows = matches.size,
            volume = document.volumeName,
            digestStatus = digestStatus,
        )
        if (status != MediaStoreResolutionStatus.RESOLVED) {
            return MediaStoreDeleteUriResolution.Unresolved(diagnostic)
        }
        val row = matches.single()
        return MediaStoreDeleteUriResolution.Resolved(
            identity = CurrentPhotoIdentity(
                documentId = document.documentId,
                documentUri = document.documentUri,
                displayName = document.displayName,
                mimeType = document.mimeType,
                sizeBytes = document.sizeBytes,
                lastModifiedMillis = document.lastModifiedMillis,
                mediaUri = row.mediaUri,
                mediaStoreVolume = row.volumeName,
                mediaStoreId = row.id,
                mediaStoreModifiedSeconds = row.dateModifiedSeconds,
                mediaStoreWidth = row.width,
                mediaStoreHeight = row.height,
                mediaStoreGenerationModified = row.generationModified,
                digestStatus = digestStatus,
                resolutionStrategy = strategy,
            ),
            diagnostic = diagnostic,
        )
    }
}

private fun MediaStoreRow.matches(
    snapshot: DeletionPhotoSnapshot,
    document: CurrentDocumentRecord,
): Boolean = mediaUri.startsWith("content://media/") &&
    id >= 0L &&
    volumeName == document.volumeName &&
    displayName == document.displayName &&
    relativePath.normalizedRelativePath() == document.mediaRelativePath.normalizedRelativePath() &&
    mimeType.equals(document.mimeType, ignoreCase = true) &&
    sizeBytes == document.sizeBytes &&
    dateModifiedSeconds == document.lastModifiedMillis / 1_000L &&
    (snapshot.width == null || width == null || snapshot.width == width) &&
    (snapshot.height == null || height == null || snapshot.height == height)

private fun String.normalizedRelativePath(): String = trim('/').let { path ->
    if (path.isEmpty()) "" else "$path/"
}

private fun unresolved(
    status: MediaStoreResolutionStatus,
    volume: String? = null,
    digestStatus: DigestRevalidationStatus = DigestRevalidationStatus.NOT_REQUIRED,
    strategy: MediaStoreResolutionStrategy = MediaStoreResolutionStrategy.NONE,
): MediaStoreDeleteUriResolution.Unresolved = MediaStoreDeleteUriResolution.Unresolved(
    diagnostic(
        status = status,
        strategy = strategy,
        matchedRows = 0,
        volume = volume,
        digestStatus = digestStatus,
    )
)

private fun diagnostic(
    status: MediaStoreResolutionStatus,
    strategy: MediaStoreResolutionStrategy,
    matchedRows: Int,
    volume: String?,
    digestStatus: DigestRevalidationStatus,
) = MediaStoreResolutionDiagnostic(
    status = status,
    strategy = strategy,
    matchedRowCount = matchedRows,
    candidateVolume = volume,
    matchingKeys = if (strategy == MediaStoreResolutionStrategy.NONE) {
        emptySet()
    } else {
        Collections.unmodifiableSet(
            linkedSetOf(
                "volume_name",
                "relative_path",
                "display_name",
                "size",
                "mime_type",
                "date_modified",
                "width_if_available",
                "height_if_available",
            )
        )
    },
    digestStatus = digestStatus,
)
