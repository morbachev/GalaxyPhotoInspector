package com.morbee.galaxyphotoinspector.data.copy

import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import java.security.MessageDigest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhotoCopyPipelineTest {
    @Test
    fun oneFileCopiesEveryByteAndVerifiesSizeAndSha256() = runTest {
        val bytes = ByteArray(16_385) { index -> (index % 251).toByte() }
        val gateway = FakeCopyGateway(mapOf("a" to bytes))

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", bytes.size.toLong()))) {}

        assertEquals(1, result.succeeded)
        assertEquals(0, result.failed)
        assertEquals(
            listOf("$SOURCE_TREE_ID/a.jpg"),
            result.successfulSourcePhotos.map { it.documentId },
        )
        assertEquals(1, result.verifiedCopyReceipts.size)
        assertEquals(
            result.verifiedCopyReceipts.single().sourceSha256,
            result.verifiedCopyReceipts.single().destinationSha256,
        )
        assertArrayEquals(bytes, gateway.completedBytes.single())
        assertEquals(
            listOf(
                "tree:provider", "list", "read:r", "create", "write:new", "read:r",
                "verify:r", "complete",
            ),
            gateway.operations,
        )
    }

    @Test
    fun multipleFilesCanPartiallySucceedWithoutHidingFailure() = runTest {
        val gateway = FakeCopyGateway(
            mapOf("a" to byteArrayOf(1), "b" to byteArrayOf(2), "c" to byteArrayOf(3)),
        ).apply { failWriteFor += "b" }

        val result = PhotoCopyPipeline(gateway).execute(
            plan(photo("a", 1), photo("b", 1), photo("c", 1)),
        ) {}

        assertEquals(3, result.total)
        assertEquals(2, result.succeeded)
        assertEquals(1, result.failed)
        assertEquals(0, result.skipped)
        assertTrue(result.issues.any { it.kind == CopyIssueKind.DESTINATION_WRITE_FAILED })
        assertEquals(
            listOf("$SOURCE_TREE_ID/a.jpg", "$SOURCE_TREE_ID/c.jpg"),
            result.successfulSourcePhotos.map { it.documentId },
        )
    }

    @Test
    fun sourceChangeBeforeCopyIsSkippedAndCreatesNothing() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1))).apply {
            changedBeforeRead += "a"
        }

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1))) {}

        assertEquals(1, result.skipped)
        assertTrue(result.issues.any { it.kind == CopyIssueKind.SOURCE_CHANGED })
        assertFalse(gateway.operations.contains("create"))
    }

    @Test
    fun sourceChangeDuringCopyRejectsAndCleansOnlyNewDestination() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1))).apply {
            changeAfterFirstRead += "a"
        }

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1))) {}

        assertEquals(1, result.skipped)
        assertEquals(1, gateway.cleanupCalls)
        assertTrue(gateway.completedBytes.isEmpty())
    }

    @Test
    fun sameAndNestedTreesAreRejectedBeforeDestinationIo() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1)))
        listOf(
            CopyTreeRelation.SAME,
            CopyTreeRelation.SOURCE_CONTAINS_DESTINATION,
            CopyTreeRelation.DESTINATION_CONTAINS_SOURCE,
        ).forEach { relation ->
            gateway.operations.clear()
            gateway.treeRelation = relation
            val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1))) {}
            assertEquals(1, result.failed)
            assertEquals(
                CopyIssueKind.SOURCE_DESTINATION_RELATION_UNSAFE,
                result.issues.single().kind,
            )
            assertEquals(listOf("tree:provider"), gateway.operations)
        }
    }

    @Test
    fun providerFailureFailsClosedBeforeDestinationIo() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1))).apply {
            treeValidationThrows = true
        }

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1))) {}

        assertEquals(CopyIssueKind.SOURCE_DESTINATION_RELATION_UNSAFE, result.issues.single().kind)
        assertEquals(listOf("tree:provider"), gateway.operations)
    }

    @Test
    fun collisionUsesSuffixAndNeverWritesExistingDestination() = runTest {
        val bytes = byteArrayOf(7)
        val gateway = FakeCopyGateway(mapOf("a" to bytes)).apply {
            existing += DestinationEntry("existing", "content://dest/existing", "a.jpg")
        }

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1))) {}

        assertEquals(listOf("a_1.jpg"), gateway.createdNames)
        assertEquals(1, result.collisionRenamed)
        assertEquals(byteArrayOf(99).toList(), gateway.existingBytes.toList())
    }

    @Test
    fun destinationCreateFailureIsReported() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1))).apply { failCreate = true }

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1))) {}

        assertEquals(1, result.failed)
        assertEquals(CopyIssueKind.DESTINATION_CREATE_FAILED, result.issues.single().kind)
    }

    @Test
    fun sourceReadFailureIsReportedWithoutDestinationWrite() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1))).apply { failSourceRead = true }

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1))) {}

        assertEquals(1, result.failed)
        assertEquals(CopyIssueKind.SOURCE_READ_FAILED, result.issues.single().kind)
        assertFalse(gateway.operations.contains("create"))
    }

    @Test
    fun sizeMismatchAndHashMismatchAreNotSuccessful() = runTest {
        val sizeGateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1))).apply {
            verificationSizeDelta = 1
        }
        val hashGateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1))).apply {
            mismatchHash = true
        }

        val sizeResult = PhotoCopyPipeline(sizeGateway).execute(plan(photo("a", 1))) {}
        val hashResult = PhotoCopyPipeline(hashGateway).execute(plan(photo("a", 1))) {}

        assertEquals(CopyIssueKind.SIZE_MISMATCH, sizeResult.issues.first().kind)
        assertEquals(CopyIssueKind.HASH_MISMATCH, hashResult.issues.first().kind)
        assertEquals(0, sizeResult.succeeded + hashResult.succeeded)
        assertEquals(1, sizeGateway.cleanupCalls)
        assertEquals(1, hashGateway.cleanupCalls)
    }

    @Test
    fun verificationReadFailureIsReportedAndCleaned() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1))).apply {
            failVerification = true
        }

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1))) {}

        assertEquals(CopyIssueKind.VERIFICATION_FAILED, result.issues.first().kind)
        assertEquals(1, gateway.cleanupCalls)
    }

    @Test
    fun incompleteCleanupFailureIsReportedAndNeverTurnsCopyIntoSuccess() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1))).apply {
            failVerification = true
            cleanupSucceeds = false
        }

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1))) {}

        assertEquals(0, result.succeeded)
        assertEquals(1, result.failed)
        assertTrue(result.issues.any { it.kind == CopyIssueKind.VERIFICATION_FAILED })
        assertTrue(result.issues.any { it.kind == CopyIssueKind.INCOMPLETE_CLEANUP_FAILED })
    }

    @Test
    fun cooperativeCancellationStopsNewCopiesAndCleansCurrentIncompleteFile() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1), "b" to byteArrayOf(2))).apply {
            suspendTransfer = true
        }
        var partial: PhotoCopyResult? = null
        val job = launch {
            try {
                PhotoCopyPipeline(gateway).execute(plan(photo("a", 1), photo("b", 1))) {}
            } catch (exception: PhotoCopyCancelledException) {
                partial = exception.partialResult
            }
        }
        runCurrent()

        job.cancel()
        advanceUntilIdle()

        assertNotNull(partial)
        assertTrue(requireNotNull(partial).cancelled)
        assertEquals(1, gateway.cleanupCalls)
        assertEquals(1, gateway.createdNames.size)
        assertTrue(gateway.completedBytes.isEmpty())
    }

    @Test
    fun zeroByteFileHasMatchingEmptySha256() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf()))

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 0))) {}

        assertEquals(1, result.succeeded)
        assertEquals(sha256(byteArrayOf()), gateway.completedHashes.single())
    }

    @Test
    fun largePayloadIsCopiedWithoutReencoding() = runTest {
        val bytes = ByteArray(8 * 1024 * 1024) { index -> (index * 31).toByte() }
        val gateway = FakeCopyGateway(mapOf("a" to bytes))

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", bytes.size.toLong()))) {}

        assertEquals(1, result.succeeded)
        assertArrayEquals(bytes, gateway.completedBytes.single())
    }

    @Test
    fun destinationListFailureFailsEveryItemWithoutCreatingFiles() = runTest {
        val gateway = FakeCopyGateway(mapOf("a" to byteArrayOf(1), "b" to byteArrayOf(2))).apply {
            failList = true
        }

        val result = PhotoCopyPipeline(gateway).execute(plan(photo("a", 1), photo("b", 1))) {}

        assertEquals(2, result.failed)
        assertTrue(result.issues.all { it.kind == CopyIssueKind.DESTINATION_LIST_FAILED })
        assertFalse(gateway.operations.contains("create"))
    }
}

private class FakeCopyGateway(
    private val sourceBytes: Map<String, ByteArray>,
) : PhotoCopyGateway {
    val operations = mutableListOf<String>()
    val existing = mutableListOf<DestinationEntry>()
    val existingBytes = byteArrayOf(99)
    val createdNames = mutableListOf<String>()
    val completedBytes = mutableListOf<ByteArray>()
    val completedHashes = mutableListOf<String>()
    val failWriteFor = mutableSetOf<String>()
    val changedBeforeRead = mutableSetOf<String>()
    val changeAfterFirstRead = mutableSetOf<String>()
    var failCreate = false
    var failSourceRead = false
    var failVerification = false
    var failList = false
    var suspendTransfer = false
    var mismatchHash = false
    var verificationSizeDelta = 0L
    var cleanupSucceeds = true
    var cleanupCalls = 0
    var treeRelation = CopyTreeRelation.DISJOINT
    var treeValidationThrows = false
    private val sourceReadCounts = mutableMapOf<String, Int>()
    private val createdBytes = mutableMapOf<String, ByteArray>()
    private val sourceByUri = mutableMapOf<String, String>()

    override suspend fun validateTreeRelationship(plan: PhotoCopyPlan): CopyTreeRelation {
        operations += "tree:provider"
        if (treeValidationThrows) error("synthetic provider error")
        return treeRelation
    }

    override suspend fun listDestination(access: CopyDestinationAccess): List<DestinationEntry>? {
        operations += "list"
        return if (failList) null else existing.toList()
    }

    override suspend fun readCurrentSource(
        plan: PhotoCopyPlan,
        photo: CopyPhotoSnapshot,
    ): CurrentCopySource? {
        operations += "read:r"
        if (failSourceRead) error("synthetic read failure")
        val count = sourceReadCounts.getOrDefault(photo.documentId, 0)
        sourceReadCounts[photo.documentId] = count + 1
        val logicalId = photo.displayName.substringBeforeLast('.')
        val changed = logicalId in changedBeforeRead ||
            (count > 0 && logicalId in changeAfterFirstRead)
        sourceByUri[photo.documentUri] = logicalId
        return CurrentCopySource(
            documentId = photo.documentId,
            documentUri = photo.documentUri,
            displayName = photo.displayName,
            mimeType = photo.mimeType,
            sizeBytes = if (changed) (photo.sizeBytes ?: 0L) + 1L else photo.sizeBytes,
            lastModifiedMillis = photo.lastModifiedMillis,
        )
    }

    override suspend fun createDestination(
        access: CopyDestinationAccess,
        mimeType: String,
        displayName: String,
    ): CreatedDestinationDocument? {
        operations += "create"
        if (failCreate) return null
        createdNames += displayName
        val uri = "content://dest/new/${createdNames.size}"
        createdBytes[uri] = byteArrayOf()
        return CreatedDestinationDocument(
            access.tree.value,
            access.documentId,
            "${access.documentId}/${createdNames.size}",
            uri,
            displayName,
        )
    }

    override suspend fun transferAndHash(
        source: CurrentCopySource,
        destination: CreatedDestinationDocument,
    ): CopyTransferDigest {
        operations += "write:new"
        if (suspendTransfer) awaitCancellation()
        val id = sourceByUri.getValue(source.documentUri)
        if (id in failWriteFor) throw CopyIoFailure(CopyIssueKind.DESTINATION_WRITE_FAILED)
        val bytes = sourceBytes.getValue(id).copyOf()
        createdBytes[destination.documentUri] = bytes
        return CopyTransferDigest(bytes.size.toLong(), sha256(bytes))
    }

    override suspend fun verifyDestination(
        destination: CreatedDestinationDocument,
    ): DestinationVerification? {
        operations += "verify:r"
        if (failVerification) return null
        val bytes = createdBytes.getValue(destination.documentUri)
        return DestinationVerification(
            sizeBytes = bytes.size + verificationSizeDelta,
            sha256 = if (mismatchHash) "mismatch" else sha256(bytes),
        )
    }

    override suspend fun completeDestination(destination: CreatedDestinationDocument) {
        operations += "complete"
        val bytes = createdBytes.remove(destination.documentUri) ?: error("not active")
        completedBytes += bytes
        completedHashes += sha256(bytes)
    }

    override suspend fun cleanupIncomplete(destination: CreatedDestinationDocument): Boolean {
        operations += "cleanup:new-only"
        cleanupCalls++
        createdBytes.remove(destination.documentUri)
        return cleanupSucceeds
    }
}

private fun plan(
    vararg photos: CopyPhotoSnapshot,
    destinationId: String = DESTINATION_TREE_ID,
) = PhotoCopyPlan(
    token = 1L,
    category = PhotoCopyCategory.MOTION_PHOTO,
    sourceTreeUri = "content://source/tree",
    sourceTreeDocumentId = SOURCE_TREE_ID,
    destination = CopyDestinationAccess(
        TreeReference("content://destination/tree"),
        destinationId,
        "Work",
    ),
    photos = photos.toList(),
)

private fun photo(id: String, size: Long) = CopyPhotoSnapshot(
    documentId = "$SOURCE_TREE_ID/$id.jpg",
    documentUri = "content://source/$id",
    displayName = "$id.jpg",
    mimeType = "image/jpeg",
    sizeBytes = size,
    lastModifiedMillis = 1_700_000_000_000L,
)

private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 0xff) }

private const val SOURCE_TREE_ID = "primary:DCIM/Camera"
private const val DESTINATION_TREE_ID = "primary:Pictures/InspectorWork"
