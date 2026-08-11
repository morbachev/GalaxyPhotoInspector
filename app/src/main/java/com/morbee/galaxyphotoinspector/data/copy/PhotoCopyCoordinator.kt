package com.morbee.galaxyphotoinspector.data.copy

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.morbee.galaxyphotoinspector.data.concurrency.executeCancellableContentResolverCall
import com.morbee.galaxyphotoinspector.data.saf.isSupportedLocalTreeUri
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.withContext

/** The only production component that creates and writes destination photo copies. */
class PhotoCopyCoordinator(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PhotoCopyExecutor, CopyTreeRelationValidator {
    private val gateway = AndroidPhotoCopyGateway(context.applicationContext, ioDispatcher)
    private val pipeline = PhotoCopyPipeline(gateway)

    override suspend fun execute(
        plan: PhotoCopyPlan,
        onProgress: (PhotoCopyProgress) -> Unit,
    ): PhotoCopyResult = withContext(ioDispatcher) {
        pipeline.execute(plan, onProgress)
    }

    override suspend fun validate(
        sourceTreeUri: String,
        sourceTreeDocumentId: String,
        destination: CopyDestinationAccess,
    ): CopyTreeRelation = withContext(ioDispatcher) {
        gateway.validateTreeRelationship(
            sourceTreeUri = sourceTreeUri,
            sourceTreeDocumentId = sourceTreeDocumentId,
            destination = destination,
        )
    }
}

private class AndroidPhotoCopyGateway(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher,
) : PhotoCopyGateway {
    private val applicationContext = context.applicationContext
    private val resolver = applicationContext.contentResolver
    private val activeCreatedUris = HashSet<String>()

    override suspend fun validateTreeRelationship(plan: PhotoCopyPlan): CopyTreeRelation =
        validateTreeRelationship(
            sourceTreeUri = plan.sourceTreeUri,
            sourceTreeDocumentId = plan.sourceTreeDocumentId,
            destination = plan.destination,
        )

    suspend fun validateTreeRelationship(
        sourceTreeUri: String,
        sourceTreeDocumentId: String,
        destination: CopyDestinationAccess,
    ): CopyTreeRelation {
        currentCoroutineContext().ensureActive()
        val sourceUri = Uri.parse(sourceTreeUri)
        val destinationUri = destination.validTreeUri() ?: return CopyTreeRelation.UNKNOWN
        if (!isSupportedLocalTreeUri(sourceUri)) return CopyTreeRelation.UNKNOWN
        val exactSourceId = runCatching { DocumentsContract.getTreeDocumentId(sourceUri) }
            .getOrNull()
            ?: return CopyTreeRelation.UNKNOWN
        if (exactSourceId != sourceTreeDocumentId) return CopyTreeRelation.UNKNOWN
        val sourceAuthority = sourceUri.authority ?: return CopyTreeRelation.UNKNOWN
        val destinationAuthority = destinationUri.authority ?: return CopyTreeRelation.UNKNOWN
        val evaluator = CopyTreeRelationEvaluator { parent, child ->
            currentCoroutineContext().ensureActive()
            val parentTreeUri = Uri.parse(parent.treeUri)
            val childTreeUri = Uri.parse(child.treeUri)
            val parentDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                parentTreeUri,
                parent.documentId,
            )
            val childDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                childTreeUri,
                child.documentId,
            )
            val parentExists = documentExists(parentDocumentUri, parent.documentId)
            val childExists = documentExists(childDocumentUri, child.documentId)
            if (parentExists != true || childExists != true) {
                ChildDocumentRelation.UNKNOWN
            } else {
                val isChild = executeCancellableContentResolverCall(ioDispatcher.asExecutor()) {
                        _, isCancelled ->
                    if (isCancelled()) throw CancellationException("Tree validation cancelled.")
                    DocumentsContract.isChildDocument(
                        resolver,
                        parentDocumentUri,
                        childDocumentUri,
                    )
                }
                if (isChild) ChildDocumentRelation.YES else ChildDocumentRelation.NO
            }
        }
        return evaluator.evaluate(
            source = CopyTreeEndpoint(sourceAuthority, sourceUri.toString(), exactSourceId),
            destination = CopyTreeEndpoint(
                destinationAuthority,
                destinationUri.toString(),
                destination.documentId,
            ),
        )
    }

    override suspend fun listDestination(
        access: CopyDestinationAccess,
    ): List<DestinationEntry>? = try {
        currentCoroutineContext().ensureActive()
        val treeUri = access.validTreeUri() ?: return null
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            access.documentId,
        )
        query(
            uri = childrenUri,
            projection = DESTINATION_LIST_PROJECTION,
        ) { cursor, checkpoint ->
            val entries = ArrayList<DestinationEntry>()
            var row = 0
            while (cursor.moveToNext()) {
                if (row % QUERY_CANCELLATION_INTERVAL == 0) {
                    checkpoint()
                }
                row++
                if (row > MAX_DESTINATION_ENTRIES) return@query null
                val id = cursor.requiredString(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val name = cursor.requiredString(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                entries += DestinationEntry(id, uri.toString(), name)
            }
            entries
        }
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        null
    }

    override suspend fun readCurrentSource(
        plan: PhotoCopyPlan,
        photo: CopyPhotoSnapshot,
    ): CurrentCopySource? = try {
        currentCoroutineContext().ensureActive()
        val treeUri = Uri.parse(plan.sourceTreeUri)
        val documentUri = Uri.parse(photo.documentUri)
        if (!isSupportedLocalTreeUri(treeUri) ||
            DocumentsContract.getTreeDocumentId(treeUri) != plan.sourceTreeDocumentId ||
            documentUri.authority != treeUri.authority ||
            DocumentsContract.getTreeDocumentId(documentUri) != plan.sourceTreeDocumentId ||
            DocumentsContract.getDocumentId(documentUri) != photo.documentId ||
            !photo.documentId.isStrictDescendantOf(plan.sourceTreeDocumentId)
        ) {
            return null
        }
        query(documentUri, SOURCE_PROJECTION) { cursor, _ ->
            if (!cursor.moveToFirst()) return@query null
            val source = CurrentCopySource(
                documentId = cursor.requiredString(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                documentUri = documentUri.toString(),
                displayName = cursor.requiredString(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                mimeType = cursor.requiredString(DocumentsContract.Document.COLUMN_MIME_TYPE),
                sizeBytes = cursor.nullableLong(DocumentsContract.Document.COLUMN_SIZE),
                lastModifiedMillis = cursor.nullableLong(
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
            )
            if (cursor.moveToNext()) null else source
        }
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        null
    }

    override suspend fun createDestination(
        access: CopyDestinationAccess,
        mimeType: String,
        displayName: String,
    ): CreatedDestinationDocument? {
        currentCoroutineContext().ensureActive()
        val treeUri = access.validTreeUri() ?: return null
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, access.documentId)
        val createdUri = DocumentsContract.createDocument(
            resolver,
            parentUri,
            mimeType,
            displayName,
        ) ?: return null
        activeCreatedUris += createdUri.toString()
        val createdId = runCatching { DocumentsContract.getDocumentId(createdUri) }.getOrNull()
        if (createdId == null || !createdId.isStrictDescendantOf(access.documentId)) {
            withContext(NonCancellable) { cleanupJustCreatedUri(createdUri) }
            return null
        }
        val provisional = CreatedDestinationDocument(
            treeUri = treeUri.toString(),
            treeDocumentId = access.documentId,
            documentId = createdId,
            documentUri = createdUri.toString(),
            displayName = displayName,
        )
        val current = try {
            query(createdUri, CREATED_PROJECTION) { cursor, _ ->
                if (!cursor.moveToFirst()) return@query null
                val id = cursor.requiredString(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val name = cursor.requiredString(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (cursor.moveToNext()) null else id to name
            }
        } catch (exception: CancellationException) {
            withContext(NonCancellable) { cleanupIncomplete(provisional) }
            throw exception
        } catch (_: Exception) {
            withContext(NonCancellable) { cleanupIncomplete(provisional) }
            return null
        }
        if (current == null || current.first != createdId || current.second != displayName) {
            withContext(NonCancellable) { cleanupIncomplete(provisional) }
            return null
        }
        return provisional
    }

    override suspend fun transferAndHash(
        source: CurrentCopySource,
        destination: CreatedDestinationDocument,
    ): CopyTransferDigest {
        currentCoroutineContext().ensureActive()
        if (destination.documentUri !in activeCreatedUris) {
            throw CopyIoFailure(CopyIssueKind.DESTINATION_WRITE_FAILED)
        }
        val sourceDescriptor = openDescriptor(Uri.parse(source.documentUri), "r")
            ?: throw CopyIoFailure(CopyIssueKind.SOURCE_READ_FAILED)
        val destinationDescriptor = try {
            openDescriptor(Uri.parse(destination.documentUri), "w")
                ?: throw CopyIoFailure(CopyIssueKind.DESTINATION_WRITE_FAILED)
        } catch (exception: Exception) {
            sourceDescriptor.close()
            throw exception
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        try {
            ParcelFileDescriptor.AutoCloseInputStream(sourceDescriptor).use { input ->
                ParcelFileDescriptor.AutoCloseOutputStream(destinationDescriptor).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = try {
                            input.read(buffer)
                        } catch (_: Exception) {
                            throw CopyIoFailure(CopyIssueKind.SOURCE_READ_FAILED)
                        }
                        if (read < 0) break
                        if (read == 0) continue
                        try {
                            output.write(buffer, 0, read)
                        } catch (_: Exception) {
                            throw CopyIoFailure(CopyIssueKind.DESTINATION_WRITE_FAILED)
                        }
                        digest.update(buffer, 0, read)
                        copied += read
                    }
                    try {
                        output.flush()
                    } catch (_: Exception) {
                        throw CopyIoFailure(CopyIssueKind.DESTINATION_WRITE_FAILED)
                    }
                }
            }
        } catch (exception: CancellationException) {
            throw exception
        }
        return CopyTransferDigest(copied, digest.digest().toHex())
    }

    override suspend fun verifyDestination(
        destination: CreatedDestinationDocument,
    ): DestinationVerification? = try {
        currentCoroutineContext().ensureActive()
        if (destination.documentUri !in activeCreatedUris) return null
        val uri = Uri.parse(destination.documentUri)
        val size = query(uri, CREATED_PROJECTION) { cursor, _ ->
            if (!cursor.moveToFirst()) return@query null
            val id = cursor.requiredString(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val displayName = cursor.requiredString(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val bytes = cursor.nullableLong(DocumentsContract.Document.COLUMN_SIZE)
            if (cursor.moveToNext() || id != destination.documentId ||
                displayName != destination.displayName
            ) {
                null
            } else {
                bytes
            }
        } ?: return null
        val descriptor = openDescriptor(uri, "r") ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        var readBytes = 0L
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                digest.update(buffer, 0, count)
                readBytes += count
            }
        }
        if (readBytes != size) return null
        DestinationVerification(size, digest.digest().toHex())
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        null
    }

    override suspend fun completeDestination(destination: CreatedDestinationDocument) {
        check(activeCreatedUris.remove(destination.documentUri)) {
            "Only an active newly-created destination can be completed."
        }
    }

    override suspend fun cleanupIncomplete(destination: CreatedDestinationDocument): Boolean {
        if (!activeCreatedUris.remove(destination.documentUri)) return false
        val treeUri = Uri.parse(destination.treeUri)
        val documentUri = Uri.parse(destination.documentUri)
        val safe = runCatching {
            isSupportedLocalTreeUri(treeUri) &&
                DocumentsContract.getTreeDocumentId(treeUri) == destination.treeDocumentId &&
                DocumentsContract.getTreeDocumentId(documentUri) == destination.treeDocumentId &&
                DocumentsContract.getDocumentId(documentUri) == destination.documentId &&
                destination.documentId.isStrictDescendantOf(destination.treeDocumentId)
        }.getOrDefault(false)
        if (!safe) return false
        return deleteCreatedDocument(documentUri)
    }

    /** Cleans only the exact URI returned by this gateway's immediately preceding create call. */
    private fun cleanupJustCreatedUri(createdUri: Uri): Boolean {
        if (!activeCreatedUris.remove(createdUri.toString())) return false
        return deleteCreatedDocument(createdUri)
    }

    private fun deleteCreatedDocument(createdUri: Uri): Boolean {
        return try {
            DocumentsContract.deleteDocument(resolver, createdUri)
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun openDescriptor(uri: Uri, mode: String): ParcelFileDescriptor? {
        return executeCancellableContentResolverCall(ioDispatcher.asExecutor()) {
                signal, isCancelled ->
            if (isCancelled()) throw CancellationException("File open cancelled.")
            resolver.openFileDescriptor(uri, mode, signal)
        }
    }

    private suspend fun <T> query(
        uri: Uri,
        projection: Array<String>,
        read: (Cursor, checkpoint: () -> Unit) -> T,
    ): T? {
        return executeCancellableContentResolverCall(ioDispatcher.asExecutor()) {
                signal, isCancelled ->
            val checkpoint = {
                if (isCancelled()) throw CancellationException("Provider query cancelled.")
            }
            resolver.query(uri, projection, null, null, null, signal)?.use { cursor ->
                checkpoint()
                read(cursor, checkpoint)
            }
        }
    }

    private suspend fun documentExists(uri: Uri, expectedDocumentId: String): Boolean? = try {
        query(
            uri = uri,
            projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
        ) { cursor, _ ->
            if (!cursor.moveToFirst()) return@query null
            val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            if (index < 0 || cursor.isNull(index)) return@query null
            val matches = cursor.getString(index) == expectedDocumentId
            if (cursor.moveToNext()) null else matches
        }
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        null
    }
}

private fun CopyDestinationAccess.validTreeUri(): Uri? {
    val uri = Uri.parse(tree.value)
    return uri.takeIf {
        isSupportedLocalTreeUri(it) &&
            runCatching { DocumentsContract.getTreeDocumentId(it) == documentId }
                .getOrDefault(false)
    }
}

private fun String.isStrictDescendantOf(root: String): Boolean =
    this != root && if (root.endsWith(':')) startsWith(root) else startsWith("$root/")

private fun Cursor.requiredString(column: String): String {
    val index = getColumnIndex(column)
    check(index >= 0 && !isNull(index)) { "Missing required document column." }
    return getString(index)
}

private fun Cursor.nullableLong(column: String): Long? {
    val index = getColumnIndex(column)
    return if (index < 0 || isNull(index)) null else getLong(index)
}

private fun ByteArray.toHex(): String = joinToString("") { byte ->
    "%02x".format(Locale.ROOT, byte.toInt() and 0xff)
}

private val DESTINATION_LIST_PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
)
private val SOURCE_PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_SIZE,
    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
)
private val CREATED_PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_SIZE,
)
private const val COPY_BUFFER_BYTES = 256 * 1024
private const val QUERY_CANCELLATION_INTERVAL = 64
private const val MAX_DESTINATION_ENTRIES = 200_000
