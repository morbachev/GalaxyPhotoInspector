package com.morbee.galaxyphotoinspector.data.saf

import android.provider.DocumentsContract
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentTreeMetadataScannerTest {
    @Test
    fun traversesOnlyChildrenReachableFromSelectedRootAndReadsImagesOnly() {
        val source = FakeDocumentTreeSource(
            rootNode = directory("root", "Selected"),
            childrenByParent = mapOf(
                "root" to listOf(
                    image("image-1", "photo.jpg", 10L),
                    directory("nested", "Nested"),
                    file("text", "notes.txt", "text/plain"),
                ),
                "nested" to listOf(image("image-2", "copy.jpg", 20L)),
                "outside" to listOf(image("outside-image", "outside.jpg", 30L)),
            ),
        )

        val result = DocumentTreeMetadataScanner(source).scan()

        assertEquals("Selected", result.folderName)
        assertEquals(setOf("photo.jpg", "Nested/copy.jpg"), result.photos.map { it.relativePath }.toSet())
        assertEquals(setOf("root", "nested"), source.queriedParents.toSet())
        assertFalse("outside" in source.queriedParents)
    }

    @Test
    fun repeatedDirectoryIdCannotCauseAnInfiniteCycle() {
        val source = FakeDocumentTreeSource(
            rootNode = directory("root", "Selected"),
            childrenByParent = mapOf(
                "root" to listOf(directory("nested", "Nested")),
                "nested" to listOf(directory("root", "BackToRoot"), image("1", "photo.jpg", 1L)),
            ),
        )

        val result = DocumentTreeMetadataScanner(source).scan()

        assertEquals(1, result.photos.size)
        assertEquals(1, source.queriedParents.count { it == "root" })
    }

    @Test
    fun sameDocumentIdListedTwiceIsNotReportedAsTwoFiles() {
        val source = FakeDocumentTreeSource(
            rootNode = directory("root", "Selected"),
            childrenByParent = mapOf(
                "root" to listOf(
                    image("same-id", "photo.jpg", 1L),
                    image("same-id", "photo.jpg", 1L),
                )
            ),
        )

        val result = DocumentTreeMetadataScanner(source).scan()

        assertEquals(1, result.photos.size)
    }

    @Test
    fun brokenSubdirectoryIsSkippedWithoutLosingOtherPhotos() {
        val source = FakeDocumentTreeSource(
            rootNode = directory("root", "Selected"),
            childrenByParent = mapOf(
                "root" to listOf(directory("broken", "Broken"), directory("good", "Good")),
                "good" to listOf(image("image", "photo.jpg", 1L)),
            ),
            failures = mapOf("broken" to IllegalStateException("malformed provider response")),
        )

        val result = DocumentTreeMetadataScanner(source).scan()

        assertEquals(listOf("Good/photo.jpg"), result.photos.map { it.relativePath })
        assertEquals(1, result.skipped.skippedDirectories)
    }

    @Test
    fun cancellationStopsTraversal() {
        val source = FakeDocumentTreeSource(
            rootNode = directory("root", "Selected"),
            childrenByParent = mapOf("root" to List(100) { image("$it", "$it.jpg", it.toLong()) }),
        )
        var checks = 0

        val failure = runCatching {
            DocumentTreeMetadataScanner(source).scan(isCancelled = { ++checks > 5 })
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
    }
}

private class FakeDocumentTreeSource(
    private val rootNode: DocumentMetadataNode,
    private val childrenByParent: Map<String, List<DocumentMetadataNode>>,
    private val failures: Map<String, RuntimeException> = emptyMap(),
) : DocumentTreeSource {
    val queriedParents = mutableListOf<String>()

    override fun root(): DocumentMetadataNode = rootNode

    override fun children(parentDocumentId: String): DocumentChildren {
        queriedParents += parentDocumentId
        failures[parentDocumentId]?.let { throw it }
        return DocumentChildren(childrenByParent[parentDocumentId].orEmpty())
    }
}

private fun directory(id: String, name: String) = DocumentMetadataNode(
    documentId = id,
    documentUri = "content://selected/document/$id",
    displayName = name,
    mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
    sizeBytes = null,
    lastModifiedMillis = null,
)

private fun image(id: String, name: String, size: Long) =
    file(id, name, "image/jpeg", size)

private fun file(
    id: String,
    name: String,
    mimeType: String,
    size: Long? = null,
) = DocumentMetadataNode(
    documentId = id,
    documentUri = "content://selected/document/$id",
    displayName = name,
    mimeType = mimeType,
    sizeBytes = size,
    lastModifiedMillis = null,
)
