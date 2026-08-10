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
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.repository.PhotoTreeRepository
import com.morbee.galaxyphotoinspector.domain.selection.LocalFolderRequiredException
import java.util.ArrayDeque
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

class SafPhotoTreeRepository internal constructor(
    private val callFactory: (TreeReference) -> CancellableBlockingCall<FolderInspection>,
    private val queryExecutor: Executor,
) : PhotoTreeRepository {
    constructor(contentResolver: ContentResolver) : this(
        callFactory = { tree -> SafTreeInspectionCall(contentResolver, tree) },
        queryExecutor = Dispatchers.IO.asExecutor(),
    )

    override suspend fun inspect(tree: TreeReference): FolderInspection =
        executeCancellableBlocking(callFactory(tree), queryExecutor)
}

private class SafTreeInspectionCall(
    contentResolver: ContentResolver,
    tree: TreeReference,
) : CancellableBlockingCall<FolderInspection> {
    private val cancellationSignal = CancellationSignal()
    private val source = ContentResolverDocumentTreeSource(
        contentResolver = contentResolver,
        tree = tree,
        cancellationSignal = cancellationSignal,
    )

    override fun execute(isCancelled: () -> Boolean): FolderInspection =
        DocumentTreeMetadataScanner(source).scan(isCancelled)

    override fun cancel() {
        cancellationSignal.cancel()
    }
}

internal data class DocumentMetadataNode(
    val documentId: String,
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

internal interface DocumentTreeSource {
    fun root(): DocumentMetadataNode

    fun children(parentDocumentId: String): List<DocumentMetadataNode>
}

internal class DocumentTreeMetadataScanner(
    private val source: DocumentTreeSource,
) {
    fun scan(isCancelled: () -> Boolean = { false }): FolderInspection {
        throwIfCancelled(isCancelled)
        val root = source.root()
        val pendingDirectories = ArrayDeque<DirectoryToVisit>()
        pendingDirectories.add(DirectoryToVisit(root.documentId, ""))
        val visitedDirectoryIds = mutableSetOf<String>()
        val visitedFileIds = mutableSetOf<String>()
        val photos = mutableListOf<PhotoMetadata>()

        while (pendingDirectories.isNotEmpty()) {
            throwIfCancelled(isCancelled)
            val directory = pendingDirectories.removeFirst()
            if (!visitedDirectoryIds.add(directory.documentId)) continue

            source.children(directory.documentId).forEach { child ->
                throwIfCancelled(isCancelled)
                val relativePath = joinPath(directory.relativePath, child.displayName)
                when {
                    child.isDirectory -> pendingDirectories.add(
                        DirectoryToVisit(child.documentId, relativePath)
                    )

                    child.isImage && visitedFileIds.add(child.documentId) -> photos.add(
                        PhotoMetadata(
                            documentId = child.documentId,
                            displayName = child.displayName,
                            relativePath = relativePath,
                            mimeType = child.mimeType,
                            sizeBytes = child.sizeBytes,
                            lastModifiedMillis = child.lastModifiedMillis,
                        )
                    )
                }
            }
        }

        return FolderInspection(
            folderName = root.displayName.ifBlank { "選択したフォルダ" },
            photos = photos,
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
        return query(rootUri).singleOrNull()
            ?: throw DocumentTreeQueryUnavailableException("Selected folder metadata was unavailable.")
    }

    override fun children(parentDocumentId: String): List<DocumentMetadataNode> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            parentDocumentId,
        )
        return query(childrenUri)
    }

    private fun query(uri: Uri): List<DocumentMetadataNode> {
        val cursor = contentResolver.query(
            uri,
            PROJECTION,
            null,
            null,
            null,
            cancellationSignal,
        ) ?: throw DocumentTreeQueryUnavailableException("The document provider returned no cursor.")

        return cursor.use { availableCursor ->
            availableCursor.readMetadataNodes(cancellationSignal)
        }
    }
}

private fun Cursor.readMetadataNodes(cancellationSignal: CancellationSignal): List<DocumentMetadataNode> {
    val documentIdColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
    val displayNameColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    val mimeTypeColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
    val sizeColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
    val lastModifiedColumn = getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
    val nodes = ArrayList<DocumentMetadataNode>(count.coerceIn(0, MAX_PREALLOCATED_ROWS))

    while (moveToNext()) {
        cancellationSignal.throwIfCanceled()
        nodes.add(
            DocumentMetadataNode(
                documentId = getString(documentIdColumn),
                displayName = getString(displayNameColumn).orEmpty(),
                mimeType = getString(mimeTypeColumn).orEmpty(),
                sizeBytes = getNullableNonNegativeLong(sizeColumn),
                lastModifiedMillis = getNullableNonNegativeLong(lastModifiedColumn),
            )
        )
    }
    return nodes
}

private fun Cursor.getNullableNonNegativeLong(columnIndex: Int): Long? =
    if (isNull(columnIndex)) null else getLong(columnIndex).takeIf { it >= 0L }

private fun joinPath(parent: String, name: String): String =
    if (parent.isEmpty()) name else "$parent/$name"

private fun throwIfCancelled(isCancelled: () -> Boolean) {
    if (isCancelled()) throw CancellationException("Document tree inspection was cancelled.")
}

internal class DocumentTreeQueryUnavailableException(message: String) : IllegalStateException(message)

private data class DirectoryToVisit(
    val documentId: String,
    val relativePath: String,
)

private val PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_SIZE,
    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
)

private const val MAX_PREALLOCATED_ROWS = 10_000
