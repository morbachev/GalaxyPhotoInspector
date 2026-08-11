package com.morbee.galaxyphotoinspector

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.morbee.galaxyphotoinspector.data.playback.MotionPhotoPlaybackCoordinator
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.ui.gallery.PhotoViewerOrigin
import com.morbee.galaxyphotoinspector.ui.gallery.PhotoViewerScreen
import com.morbee.galaxyphotoinspector.ui.gallery.PhotoViewerSession
import com.morbee.galaxyphotoinspector.ui.thumbnail.PhotoThumbnailLoader
import com.morbee.galaxyphotoinspector.ui.thumbnail.PhotoThumbnailRequest
import com.morbee.galaxyphotoinspector.ui.thumbnail.ThumbnailFailureReason
import com.morbee.galaxyphotoinspector.ui.thumbnail.ThumbnailResult
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoViewerInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun arbitraryInitialPageAndPreviewFailuresRemainBrowsable() {
        val loads = AtomicInteger()
        val photos = List(10) { index -> photo("photo-$index") }
        val session = requireNotNull(
            PhotoViewerSession.create(
                origin = PhotoViewerOrigin.MANUAL,
                orderedPhotos = photos,
                openedDocumentId = "photo-5",
            )
        )
        val loader = object : PhotoThumbnailLoader {
            override suspend fun load(request: PhotoThumbnailRequest) =
                ThumbnailResult.Failed(ThumbnailFailureReason.UNSUPPORTED).also {
                    loads.incrementAndGet()
                }

            override fun clearMemory() = Unit
        }
        val playbackCoordinator = MotionPhotoPlaybackCoordinator(
            InstrumentationRegistry.getInstrumentation().targetContext
        )

        composeRule.setContent {
            MaterialTheme {
                PhotoViewerScreen(
                    session = session,
                    selectedTree = TreeReference("content://selected/tree/root"),
                    thumbnailLoader = loader,
                    playbackCoordinator = playbackCoordinator,
                    selectedPhotoIds = emptySet(),
                    selectionEnabled = true,
                    controlsEnabled = true,
                    onPageSettled = {},
                    onTogglePhotoSelection = {},
                    onRequestMotionDiagnostic = {},
                )
            }
        }

        composeRule.onNodeWithText("6 / 10").assertIsDisplayed()
        composeRule.onNodeWithText("photo-5.jpg").assertIsDisplayed()
        composeRule.onNodeWithText("未対応形式").assertIsDisplayed()
        assertTrue("only current and adjacent pages may load", loads.get() <= 3)
    }

    private fun photo(id: String) = PhotoMetadata(
        documentId = id,
        documentUri = "content://selected/document/$id",
        displayName = "$id.jpg",
        relativePath = "Pictures/$id.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1_000_000L,
        lastModifiedMillis = 1_700_000_000_000L,
        width = 4_000,
        height = 3_000,
    )
}
