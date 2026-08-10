package com.morbee.galaxyphotoinspector

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.morbee.galaxyphotoinspector.data.deletion.MAX_DELETE_REQUEST_ITEMS
import com.morbee.galaxyphotoinspector.data.deletion.PhotoDeletionCoordinator
import com.morbee.galaxyphotoinspector.data.deletion.TooManyPhotosSelectedException
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoDeletionCoordinatorInstrumentedTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun unsupportedSyntheticDocumentUriIsRejectedWithoutFallbackDeletion() = runBlocking {
        val prepared = PhotoDeletionCoordinator(context).prepare(listOf(photo("unsupported")))

        assertEquals(1, prepared.selectedCount)
        assertEquals(0, prepared.deletableCount)
        assertEquals(1, prepared.unavailableCount)
    }

    @Test
    fun moreThanOsRequestLimitIsRejectedBeforeUriConversion() = runBlocking {
        val selected = List(MAX_DELETE_REQUEST_ITEMS + 1) { index -> photo(index.toString()) }

        val failure = runCatching {
            PhotoDeletionCoordinator(context).prepare(selected)
        }.exceptionOrNull()

        assertTrue(failure is TooManyPhotosSelectedException)
    }

    private fun photo(id: String) = PhotoMetadata(
        documentId = id,
        documentUri = "content://synthetic.invalid.documents/document/$id",
        displayName = "$id.jpg",
        relativePath = "$id.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1L,
        lastModifiedMillis = null,
    )
}
