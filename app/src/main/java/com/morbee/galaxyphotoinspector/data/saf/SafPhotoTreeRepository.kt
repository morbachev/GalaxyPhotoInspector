package com.morbee.galaxyphotoinspector.data.saf

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import com.morbee.galaxyphotoinspector.data.concurrency.CancellableBlockingCall
import com.morbee.galaxyphotoinspector.data.concurrency.executeCancellableBlocking
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.SkipSummary
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.repository.DiscoveryProgress
import com.morbee.galaxyphotoinspector.domain.repository.PhotoTreeRepository
import com.morbee.galaxyphotoinspector.domain.selection.LocalFolderRequiredException
import java.util.ArrayDeque
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

class SafPhotoTreeRepository internal constructor(
    private val callFactory: (
        TreeReference,
        (DiscoveryProgress) -> Unit,
    ) -> CancellableBlockingCall<FolderInspection>,
    private val queryExecutor: Executor,
) : PhotoTreeRepository {
    constructor(contentResolver: ContentResolver) : this(
        callFactory = { tree, onProgress ->
            SafTreeInspectionCall(contentResolver, tree, onProgress)
        },
        queryExecutor = Dispatchers.IO.asExecutor(),
    )

    override suspend fun inspect(
        tree: TreeReference,
        onProgress: (DiscoveryProgress) -> Unit,
    ): FolderInspection = executeCancellableBlocking(callFactory(tree, onProgress), queryExecutor)
}

private class SafTreeInspectionCall(
    contentResolver: ContentResolver,
    tree: TreeReference,
    private val onProgress: (DiscoveryProgress) -> Unit,
) : CancellableBlockingCall<FolderInspection> {
    private val cancellationSignal = CancellationSignal()
    private val source = ContentResolverDocumentTreeSource(
        contentResolver = contentResolver,
        tree = tree,
        cancellationSignal = cancellationSignal,
    )

    override fun execute(isCancelled: () -> Boolean): FolderInspection =
        DocumentTreeMetadataScanner(source).scan(isCancelled, onProgress)

    override fun cancel() {
        cancellationSignal.cancel()
    }
}

internal data class DocumentMetadataNode(
    val documentId: String,
    val documentUri: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
) {
    val isDirectory: Boolean
        get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR

    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true)
}

internal data class DocumentChildren(
    val nodes: List<DocumentMetadataNode>,
    val malformedRows: Int = 0,
)

internal interface DocumentTreeSource {
    fun root(): DocumentMetadataNode

    fun children(parentDocumentId: String): DocumentChildren
}

internal class DocumentTreeMetadataScanner(
    private val source: DocumentTreeSource,
) {
    fun scan(
        isCancelled: () -> Boolean = { false },
        onProgress: (DiscoveryProgress) -> Unit = {},
    ): FolderInspection {
        throwIfCancelled(isCancelled)
        val root = source.root()
        val pendingDirectories = ArrayDeque<DirectoryToVisit>()
        pendingDirectories.add(DirectoryToVisit(root.documentId, "", isRoot = true))
        val visitedDirectoryIds = mutableSetOf<String>()
        val visitedFileIds = mutableSetOf<String>()
        val photos = mutableListOf<PhotoMetadata>()
        var visitedEntries = 0
        var malformedRows = 0
        var skippedDirectories = 0
        var securityFailures = 0

        while (pendingDirectories.isNotEmpty()) {
            throwIfCancelled(isCancelled)
            val directory = pendingDirectories.removeFirst()
            if (!visitedDirectoryIds.add(directory.documentId)) continue

            val children = try {
                source.children(directory.documentId)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: SecurityException) {
                if (directory.isRoot) throw exception
                securityFailures++
                publishProgress(onProgress, visitedEntries, photos.size, skippedCount(
                    malformedRows,
                    skippedDirectories,
                    securityFailures,
                ))
                continue
            } catch (_: RuntimeException) {
                if (directory.isRoot) throw DocumentTreeQueryUnavailableException(
                    "The selected folder could not be enumerated."
                )
                skippedDirectories++
                publishProgress(onProgress, visitedEntries, photos.size, skippedCount(
                    malformedRows,
                    skippedDirectories,
                    securityFailures,
                ))
                continue
            }
            malformedRows += children.malformedRows
            children.nodes.forEach { child ->
                throwIfCancelled(isCancelled)
                visitedEntries++
                val relativePath = joinPath(directory.relativePath, child.displayName)
                when {
                    child.isDirectory -> pendingDirectories.add(
                        DirectoryToVisit(child.documentId, relativePath, isRoot = false)
                    )

                    child.isImage && visitedFileIds.add(child.documentId) -> photos.add(
                        PhotoMetadata(
                            documentId = child.documentId,
                            documentUri = child.documentUri,
                            displayName = child.displayName,
                            relativePath = relativePath,
                            mimeType = child.mimeType,
                            sizeBytes = child.sizeBytes,
                            lastModifiedMillis = child.lastModifiedMillis,
                        )
                    )
                }
                if (visitedEntries % PROGRESS_INTERVAL == 0) {
                    publishProgress(onProgress, visitedEntries, photos.size, skippedCount(
                        malformedRows,
                        skippedDirectories,
                        securityFailures,
                    ))
                }
            }
        }
        publishProgress(onProgress, visitedEntries, photos.size, skippedCount(
            malformedRows,
            skippedDirectories,
            securityFailures,
        ))

        return FolderInspection(
            folderName = root.displayName.ifBlank { "選択したフォルダ" },
            photos = photos,
            skipped = SkipSummary(
                malformedDocumentRows = malformedRows,
                skippedDirectories = skippedDirectories,
                securityFailures = securityFailures,
            ),
        )
    }
}

private class ContentResolverDocumentTreeSource(
    private val contentResolver: ContentResolver,
    tree: TreeReference,
    private val cancellationSignal: CancellationSignal,
) : DocumentTreeSource {
    private val treeUri = Uri.parse(tree.value).also { uri ->
        if (!isSupportedLocalTreeUri(uri)) throw LocalFolderRequiredException()
    }
    private val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)

    override fun root(): DocumentMetadataNode {
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocumentId)
        return query(rootUri).nodes.singleOrNull()
            ?: throw DocumentTreeQueryUnavailableException("Selected folder metadata was unavailable.")
    }

    override fun children(parentDocumentId: String): DocumentChildren {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            parentDocumentId,
        )
        return query(childrenUri)
    }

    private fun query(uri: Uri): DocumentChildren {
        val cursor = contentResolver.query(
            uri,
            PROJECTION,
            null,
            null,
            null,
            cancellationSignal,
        ) ?: throw DocumentTreeQueryUnavailableException("The document provider returned no cursor.")

        return cursor.use { availableCursor ->
            availableCursor.readMetadataNodes(treeUri, cancellationSignal)
        }
    }
}

private fun Cursor.readMetadataNodes(
    treeUri: Uri,
    cancellationSignal: CancellationSignal,
): DocumentChildren {
    val documentIdColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
    val displayNameColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    val mimeTypeColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
    val sizeColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
    val lastModifiedColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
    val nodes = ArrayList<DocumentMetadataNode>(count.coerceIn(0, MAX_PREALLOCATED_ROWS))
    var malformedRows = 0

    while (moveToNext()) {
        cancellationSignal.throwIfCanceled()
        try {
            val documentId = getString(documentIdColumn)
            nodes.add(
                DocumentMetadataNode(
                    documentId = documentId,
                    documentUri = DocumentsContract.buildDocumentUriUsingTree(
                        treeUri,
                        documentId,
                    ).toString(),
                    displayName = getString(displayNameColumn).orEmpty(),
                    mimeType = getString(mimeTypeColumn).orEmpty(),
                    sizeBytes = getNullableNonNegativeLong(sizeColumn),
                    lastModifiedMillis = getNullableNonNegativeLong(lastModifiedColumn),
                )
            )
        } catch (_: RuntimeException) {
            malformedRows++
        }
    }
    return DocumentChildren(nodes, malformedRows)
}

private fun Cursor.getNullableNonNegativeLong(columnIndex: Int): Long? =
    if (isNull(columnIndex)) null else getLong(columnIndex).takeIf { it >= 0L }

private fun joinPath(parent: String, name: String): String =
    if (parent.isEmpty()) name else "$parent/$name"

private fun throwIfCancelled(isCancelled: () -> Boolean) {
    if (isCancelled()) throw CancellationException("Document tree inspection was cancelled.")
}

private fun publishProgress(
    onProgress: (DiscoveryProgress) -> Unit,
    visitedEntries: Int,
    photos: Int,
    skipped: Int,
) {
    onProgress(DiscoveryProgress(visitedEntries, photos, skipped))
}

private fun skippedCount(malformedRows: Int, skippedDirectories: Int, securityFailures: Int) =
    malformedRows + skippedDirectories + securityFailures

internal class DocumentTreeQueryUnavailableException(message: String) : IllegalStateException(message)

private data class DirectoryToVisit(
    val documentId: String,
    val relativePath: String,
    val isRoot: Boolean,
)

private val PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_SIZE,
    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
)

private const val MAX_PREALLOCATED_ROWS = 10_000
private const val PROGRESS_INTERVAL = 100
