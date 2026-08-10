package com.morbee.galaxyphotoinspector.domain.duplicate

import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateCandidateAnalyzerTest {
    private val analyzer = DuplicateCandidateAnalyzer()

    @Test
    fun commonCopySuffixesBecomeOneFilenameCandidateGroup() {
        val photos = listOf(
            photo("1", "photo.jpg", 10L),
            photo("2", "photo (1).jpg", 20L),
            photo("3", "photo - コピー.jpg", 30L),
            photo("4", "photo_copy.jpg", 40L),
        )

        val result = analyzer.analyze(photos)

        assertEquals(1, result.filenameCandidates.size)
        assertEquals(photos.map { it.displayName }.toSet(), result.filenameCandidates.single().files.map { it.displayName }.toSet())
        assertTrue(result.exactSizeCandidates.isEmpty())
        assertTrue(result.highConfidenceCandidates.isEmpty())
    }

    @Test
    fun exactSizeAndHighConfidenceAreSeparateCategories() {
        val photos = listOf(
            photo("1", "photo.jpg", 100L),
            photo("2", "photo (1).jpg", 100L),
            photo("3", "unrelated.jpg", 100L),
            photo("4", "photo_copy.jpg", 200L),
        )

        val result = analyzer.analyze(photos)

        assertEquals(1, result.filenameCandidates.size)
        assertEquals(3, result.filenameCandidates.single().files.size)
        assertEquals(1, result.exactSizeCandidates.size)
        assertEquals(3, result.exactSizeCandidates.single().files.size)
        assertEquals(1, result.highConfidenceCandidates.size)
        assertEquals(setOf("photo.jpg", "photo (1).jpg"), result.highConfidenceCandidates.single().files.map { it.displayName }.toSet())
    }

    @Test
    fun unknownSizesAndDifferentExtensionsDoNotCreateFalseGroups() {
        val photos = listOf(
            photo("1", "photo.jpg", null),
            photo("2", "photo (1).png", null),
        )

        val result = analyzer.analyze(photos)

        assertTrue(result.filenameCandidates.isEmpty())
        assertTrue(result.exactSizeCandidates.isEmpty())
        assertTrue(result.highConfidenceCandidates.isEmpty())
    }

    @Test
    fun normalizationIsCaseAndWidthInsensitive() {
        assertEquals("photo.jpg", analyzer.filenameKey("ＰＨＯＴＯ (１).JPG"))
    }
}

private fun photo(id: String, name: String, size: Long?) = PhotoMetadata(
    documentId = id,
    displayName = name,
    relativePath = "folder/$name",
    mimeType = "image/jpeg",
    sizeBytes = size,
    lastModifiedMillis = null,
)
