package com.morbee.galaxyphotoinspector.data.copy

import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal interface PhotoCopyGateway {
    suspend fun validateTreeRelationship(plan: PhotoCopyPlan): CopyTreeRelation

    suspend fun listDestination(access: CopyDestinationAccess): List<DestinationEntry>?

    suspend fun readCurrentSource(plan: PhotoCopyPlan, photo: CopyPhotoSnapshot): CurrentCopySource?

    suspend fun createDestination(
        access: CopyDestinationAccess,
        mimeType: String,
        displayName: String,
    ): CreatedDestinationDocument?

    suspend fun transferAndHash(
        source: CurrentCopySource,
        destination: CreatedDestinationDocument,
    ): CopyTransferDigest

    suspend fun verifyDestination(
        destination: CreatedDestinationDocument,
    ): DestinationVerification?

    suspend fun completeDestination(destination: CreatedDestinationDocument)

    suspend fun cleanupIncomplete(destination: CreatedDestinationDocument): Boolean
}

internal class CopyIoFailure(val kind: CopyIssueKind) : Exception(kind.name)

internal class PhotoCopyCancelledException(
    val partialResult: PhotoCopyResult,
    cause: CancellationException,
) : CancellationException("Photo copy was cancelled.") {
    init {
        initCause(cause)
    }
}

internal class PhotoCopyPipeline(
    private val gateway: PhotoCopyGateway,
) {
    suspend fun execute(
        plan: PhotoCopyPlan,
        onProgress: (PhotoCopyProgress) -> Unit,
    ): PhotoCopyResult {
        require(plan.token > 0L)
        require(plan.photos.isNotEmpty())
        val results = ResultAccumulator(plan)
        onProgress(results.progress())
        try {
            val relation = try {
                gateway.validateTreeRelationship(plan)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                CopyTreeRelation.UNKNOWN
            }
            if (relation != CopyTreeRelation.DISJOINT) {
                return results.failEveryItem(
                    CopyIssueKind.SOURCE_DESTINATION_RELATION_UNSAFE,
                    onProgress,
                )
            }
            currentCoroutineContext().ensureActive()
            val existing = try {
                gateway.listDestination(plan.destination)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                null
            } ?: return results.failEveryItem(CopyIssueKind.DESTINATION_LIST_FAILED, onProgress)
            val knownNames = existing.mapTo(HashSet(existing.size)) { it.displayName.normalizedName() }
            val knownUris = existing.mapTo(HashSet(existing.size), DestinationEntry::documentUri)

            plan.photos.forEach { photo ->
                currentCoroutineContext().ensureActive()
                copyOne(
                    plan = plan,
                    photo = photo,
                    knownNames = knownNames,
                    knownUris = knownUris,
                    results = results,
                )
                onProgress(results.progress())
            }
            return results.result(cancelled = false)
        } catch (exception: CancellationException) {
            throw PhotoCopyCancelledException(results.result(cancelled = true), exception)
        }
    }

    private suspend fun copyOne(
        plan: PhotoCopyPlan,
        photo: CopyPhotoSnapshot,
        knownNames: MutableSet<String>,
        knownUris: MutableSet<String>,
        results: ResultAccumulator,
    ) {
        val before = try {
            gateway.readCurrentSource(plan, photo)
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            results.failed(photo, CopyIssueKind.SOURCE_READ_FAILED)
            return
        }
        if (before == null || !photo.matches(before)) {
            results.skipped(photo, CopyIssueKind.SOURCE_CHANGED)
            return
        }
        val safeName = collisionSafeName(photo.displayName, knownNames)
        if (safeName == null) {
            results.skipped(photo, CopyIssueKind.NAME_COLLISION_EXHAUSTED)
            return
        }

        var created: CreatedDestinationDocument? = null
        var completed = false
        try {
            created = gateway.createDestination(plan.destination, photo.mimeType, safeName)
            if (created == null ||
                created.treeUri != plan.destination.tree.value ||
                created.treeDocumentId != plan.destination.documentId ||
                created.displayName != safeName ||
                created.documentUri in knownUris
            ) {
                results.failed(photo, CopyIssueKind.DESTINATION_CREATE_FAILED)
                return
            }
            // Reserve the name/URI even if later verification fails; cleanup itself can fail.
            knownNames += safeName.normalizedName()
            knownUris += created.documentUri
            currentCoroutineContext().ensureActive()
            val transfer = try {
                gateway.transferAndHash(before, created)
            } catch (failure: CopyIoFailure) {
                results.failed(photo, failure.kind)
                return
            }
            val after = try {
                gateway.readCurrentSource(plan, photo)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                results.failed(photo, CopyIssueKind.SOURCE_READ_FAILED)
                return
            }
            if (after == null || before != after || !photo.matches(after)) {
                results.skipped(photo, CopyIssueKind.SOURCE_CHANGED)
                return
            }
            val destination = gateway.verifyDestination(created)
            if (destination == null) {
                results.failed(photo, CopyIssueKind.VERIFICATION_FAILED)
                return
            }
            if (transfer.bytesCopied != before.sizeBytes || destination.sizeBytes != before.sizeBytes) {
                results.failed(photo, CopyIssueKind.SIZE_MISMATCH)
                return
            }
            if (transfer.sha256 != destination.sha256) {
                results.failed(photo, CopyIssueKind.HASH_MISMATCH)
                return
            }
            gateway.completeDestination(created)
            completed = true
            results.succeeded(
                photo = photo,
                renamed = safeName != photo.displayName,
                sourceSha256 = transfer.sha256,
                destinationSha256 = destination.sha256,
            )
        } catch (exception: CancellationException) {
            throw exception
        } catch (failure: CopyIoFailure) {
            results.failed(photo, failure.kind)
        } catch (_: Exception) {
            results.failed(photo, CopyIssueKind.DESTINATION_WRITE_FAILED)
        } finally {
            if (created != null && !completed) {
                withContext(NonCancellable) {
                    cleanupOrRecord(photo, created, results)
                }
            }
        }
    }

    private suspend fun cleanupOrRecord(
        photo: CopyPhotoSnapshot,
        created: CreatedDestinationDocument,
        results: ResultAccumulator,
    ) {
        if (!gateway.cleanupIncomplete(created)) {
            results.issue(photo, CopyIssueKind.INCOMPLETE_CLEANUP_FAILED)
        }
    }
}

internal fun collisionSafeName(
    originalName: String,
    knownNames: Set<String>,
): String? {
    if (!originalName.isSafeDisplayName()) return null
    if (originalName.normalizedName() !in knownNames) return originalName
    val dot = originalName.lastIndexOf('.').takeIf { it > 0 }
    val stem = if (dot == null) originalName else originalName.substring(0, dot)
    val extension = if (dot == null) "" else originalName.substring(dot)
    for (suffix in 1..MAX_COLLISION_SUFFIX) {
        val candidate = "${stem}_$suffix$extension"
        if (candidate.length <= MAX_DISPLAY_NAME_CHARS && candidate.normalizedName() !in knownNames) {
            return candidate
        }
    }
    return null
}

private fun CopyPhotoSnapshot.matches(current: CurrentCopySource): Boolean {
    val snapshotSize = sizeBytes?.takeIf { it >= 0L } ?: return false
    val snapshotModified = lastModifiedMillis?.takeIf { it > 0L } ?: return false
    return documentId.isNotBlank() &&
        documentUri.isNotBlank() &&
        displayName.isSafeDisplayName() &&
        mimeType.startsWith("image/", ignoreCase = true) &&
        documentId == current.documentId &&
        documentUri == current.documentUri &&
        displayName == current.displayName &&
        mimeType == current.mimeType &&
        snapshotSize == current.sizeBytes &&
        snapshotModified == current.lastModifiedMillis
}

private class ResultAccumulator(private val plan: PhotoCopyPlan) {
    private var succeeded = 0
    private var failed = 0
    private var skipped = 0
    private var collisionRenamed = 0
    private var omittedIssues = 0
    private val issues = ArrayList<CopyIssue>()
    private val successfulSourcePhotos = ArrayList<CopyPhotoSnapshot>()
    private val verifiedCopyReceipts = ArrayList<VerifiedCopyReceipt>()

    fun succeeded(
        photo: CopyPhotoSnapshot,
        renamed: Boolean,
        sourceSha256: String,
        destinationSha256: String,
    ) {
        succeeded++
        successfulSourcePhotos += photo
        verifiedCopyReceipts += VerifiedCopyReceipt(
            source = photo,
            sourceSha256 = sourceSha256,
            destinationSha256 = destinationSha256,
        )
        if (renamed) collisionRenamed++
    }

    fun failed(photo: CopyPhotoSnapshot, kind: CopyIssueKind) {
        failed++
        issue(photo, kind)
    }

    fun skipped(photo: CopyPhotoSnapshot, kind: CopyIssueKind) {
        skipped++
        issue(photo, kind)
    }

    fun issue(photo: CopyPhotoSnapshot, kind: CopyIssueKind) {
        if (issues.size < MAX_COPY_ISSUES_RETAINED) {
            issues += CopyIssue(photo.displayName, kind)
        } else {
            omittedIssues++
        }
    }

    fun progress() = PhotoCopyProgress(
        total = plan.photos.size,
        completed = succeeded + failed + skipped,
        succeeded = succeeded,
        failed = failed,
        skipped = skipped,
    )

    fun result(cancelled: Boolean) = PhotoCopyResult(
        category = plan.category,
        destinationName = plan.destination.displayName,
        total = plan.photos.size,
        succeeded = succeeded,
        failed = failed,
        skipped = skipped,
        collisionRenamed = collisionRenamed,
        cancelled = cancelled,
        issues = issues.toList(),
        omittedIssueCount = omittedIssues,
        successfulSourcePhotos = java.util.Collections.unmodifiableList(
            ArrayList(successfulSourcePhotos)
        ),
        verifiedCopyReceipts = java.util.Collections.unmodifiableList(
            ArrayList(verifiedCopyReceipts)
        ),
    )

    fun failEveryItem(
        kind: CopyIssueKind,
        onProgress: (PhotoCopyProgress) -> Unit,
    ): PhotoCopyResult {
        plan.photos.forEach { photo -> failed(photo, kind) }
        onProgress(progress())
        return result(cancelled = false)
    }
}

private fun String.isSafeDisplayName(): Boolean =
    isNotBlank() && length <= MAX_DISPLAY_NAME_CHARS && '/' !in this && '\u0000' !in this

private fun String.normalizedName(): String = lowercase(Locale.ROOT)

private const val MAX_COLLISION_SUFFIX = 10_000
private const val MAX_DISPLAY_NAME_CHARS = 255
