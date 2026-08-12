package com.morbee.galaxyphotoinspector.data.deletion

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaStoreDeleteUriResolverTest {
    @Test
    fun directPlatformRowResolvesUniqueCompoundIdentity() = runTest {
        val gateway = FakeGateway(direct = MediaRowsLookup.Found(listOf(row())))

        val result = resolver(gateway).resolve(TREE, photo())

        assertTrue(result is MediaStoreDeleteUriResolution.Resolved)
        result as MediaStoreDeleteUriResolution.Resolved
        assertEquals("content://media/external_primary/images/media/42", result.identity.mediaUri)
        assertEquals(
            MediaStoreResolutionStrategy.DIRECT_DOCUMENT_CONVERSION,
            result.diagnostic.strategy,
        )
    }

    @Test
    fun unavailableDirectConversionUsesUniqueCompoundMetadataQuery() = runTest {
        val gateway = FakeGateway(
            direct = MediaRowsLookup.NotAvailable,
            fallback = MediaRowsLookup.Found(listOf(row())),
        )

        val result = resolver(gateway).resolve(TREE, photo())

        assertTrue(result is MediaStoreDeleteUriResolution.Resolved)
        assertEquals(
            MediaStoreResolutionStrategy.COMPOUND_METADATA_QUERY,
            result.diagnostic.strategy,
        )
    }

    @Test
    fun wrongVolumeNeverResolves() = runTest {
        val result = resolver(
            FakeGateway(direct = MediaRowsLookup.Found(listOf(row(volume = "0123-4567"))))
        ).resolve(TREE, photo())

        assertStatus(MediaStoreResolutionStatus.STALE_METADATA, result)
    }

    @Test
    fun noRowsIsNotFound() = runTest {
        val result = resolver(FakeGateway()).resolve(TREE, photo())

        assertStatus(MediaStoreResolutionStatus.NOT_FOUND, result)
    }

    @Test
    fun multipleExactRowsAreAmbiguous() = runTest {
        val result = resolver(
            FakeGateway(
                direct = MediaRowsLookup.Found(
                    listOf(row(id = 42), row(id = 43))
                )
            )
        ).resolve(TREE, photo())

        assertStatus(MediaStoreResolutionStatus.AMBIGUOUS, result)
    }

    @Test
    fun providerFailureIsReportedWithoutFallback() = runTest {
        val result = resolver(
            FakeGateway(direct = MediaRowsLookup.ProviderError)
        ).resolve(TREE, photo())

        assertStatus(MediaStoreResolutionStatus.PROVIDER_ERROR, result)
    }

    @Test
    fun currentDocumentMetadataMismatchIsStale() = runTest {
        val result = resolver(
            FakeGateway(document = DocumentLookup.Stale)
        ).resolve(TREE, photo())

        assertStatus(MediaStoreResolutionStatus.STALE_METADATA, result)
    }

    @Test
    fun unsupportedSourceIsReported() = runTest {
        val result = resolver(
            FakeGateway(document = DocumentLookup.Unsupported)
        ).resolve(TREE, photo())

        assertStatus(MediaStoreResolutionStatus.UNSUPPORTED_SOURCE, result)
    }

    @Test
    fun moveDigestMismatchFailsClosedBeforeRowResolution() = runTest {
        val expected = "a".repeat(64)
        val result = resolver(
            FakeGateway(direct = MediaRowsLookup.Found(listOf(row())), digest = "b".repeat(64))
        ).resolve(TREE, photo().copy(expectedSourceSha256 = expected))

        assertStatus(MediaStoreResolutionStatus.STALE_METADATA, result)
        assertEquals(DigestRevalidationStatus.MISMATCH, result.diagnostic.digestStatus)
    }

    private fun assertStatus(
        status: MediaStoreResolutionStatus,
        result: MediaStoreDeleteUriResolution,
    ) {
        assertTrue(result is MediaStoreDeleteUriResolution.Unresolved)
        assertEquals(status, result.diagnostic.status)
    }
}

private class FakeGateway(
    private val document: DocumentLookup = DocumentLookup.Found(document()),
    private val direct: MediaRowsLookup = MediaRowsLookup.NotAvailable,
    private val fallback: MediaRowsLookup = MediaRowsLookup.NotAvailable,
    private val digest: String? = "a".repeat(64),
) : MediaStoreDeleteUriGateway {
    override suspend fun readCurrentDocument(
        selectedTreeUri: String,
        snapshot: DeletionPhotoSnapshot,
    ) = document

    override suspend fun directRows(document: CurrentDocumentRecord) = direct

    override suspend fun compoundRows(document: CurrentDocumentRecord) = fallback

    override suspend fun sha256(documentUri: String) = digest
}

private fun resolver(gateway: MediaStoreDeleteUriGateway) =
    DefaultMediaStoreDeleteUriResolver(gateway)

private fun document() = CurrentDocumentRecord(
    documentId = "primary:DCIM/Camera/a.jpg",
    documentUri = "content://com.android.externalstorage.documents/document/a",
    displayName = "a.jpg",
    mimeType = "image/jpeg",
    sizeBytes = 100L,
    lastModifiedMillis = 1_700_000_000_000L,
    volumeName = "external_primary",
    mediaRelativePath = "DCIM/Camera/",
)

private fun row(
    id: Long = 42L,
    volume: String = "external_primary",
) = MediaStoreRow(
    mediaUri = "content://media/$volume/images/media/$id",
    id = id,
    volumeName = volume,
    displayName = "a.jpg",
    relativePath = "DCIM/Camera/",
    mimeType = "image/jpeg",
    sizeBytes = 100L,
    dateModifiedSeconds = 1_700_000_000L,
    width = 4_000,
    height = 3_000,
    generationModified = 9L,
)

private fun photo() = DeletionPhotoSnapshot(
    documentId = "primary:DCIM/Camera/a.jpg",
    documentUri = "content://com.android.externalstorage.documents/document/a",
    displayName = "a.jpg",
    relativePath = "a.jpg",
    mimeType = "image/jpeg",
    sizeBytes = 100L,
    lastModifiedMillis = 1_700_000_000_000L,
    width = 4_000,
    height = 3_000,
)

private const val TREE =
    "content://com.android.externalstorage.documents/tree/primary%3ADCIM"
