package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.PhotoAccess
import com.morbee.galaxyphotoinspector.domain.model.PhotoSummary
import com.morbee.galaxyphotoinspector.domain.permission.PhotoAccessProvider
import com.morbee.galaxyphotoinspector.domain.repository.PhotoRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GalleryViewModelTest {

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun deniedAccessDoesNotQueryMediaStore() = runTest {
        setMainDispatcher()
        var repositoryWasCalled = false
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository {
                repositoryWasCalled = true
                emptyList()
            },
            photoAccessProvider = PhotoAccessProvider { PhotoAccess.DENIED },
        )

        viewModel.refresh()
        advanceUntilIdle()

        assertFalse(repositoryWasCalled)
        assertEquals(PhotoAccess.DENIED, viewModel.uiState.value.access)
        assertFalse(viewModel.uiState.value.hasLoaded)
    }

    @Test
    fun fullAndPartialAccessLoadMediaStorePhotos() = runTest {
        for (access in listOf(PhotoAccess.FULL, PhotoAccess.PARTIAL)) {
            setMainDispatcher()
            val viewModel = GalleryViewModel(
                photoRepository = PhotoRepository { emptyList() },
                photoAccessProvider = PhotoAccessProvider { access },
            )

            viewModel.refresh()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(access, state.access)
            assertTrue(state.hasLoaded)
            assertFalse(state.isLoading)
            assertTrue(state.photos.isEmpty())
            assertNull(state.error)
        }
    }

    @Test
    fun fullToPartialClearsFullListBeforeReload() = runTest {
        setMainDispatcher()
        var access = PhotoAccess.FULL
        val partialLoad = CompletableDeferred<List<PhotoSummary>>()
        var queryCount = 0
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository {
                queryCount++
                if (queryCount == 1) emptyList() else partialLoad.await()
            },
            photoAccessProvider = PhotoAccessProvider { access },
        )
        viewModel.refresh()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.hasLoaded)

        access = PhotoAccess.PARTIAL
        viewModel.refresh()
        runCurrent()

        val loadingState = viewModel.uiState.value
        assertEquals(PhotoAccess.PARTIAL, loadingState.access)
        assertTrue(loadingState.photos.isEmpty())
        assertFalse(loadingState.hasLoaded)
        partialLoad.complete(emptyList())
        advanceUntilIdle()
    }

    @Test
    fun partialToDeniedCancelsQueryAndClearsPhotos() = runTest {
        setMainDispatcher()
        var access = PhotoAccess.PARTIAL
        var queryCancelled = false
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository {
                try {
                    awaitCancellation()
                } finally {
                    queryCancelled = true
                }
            },
            photoAccessProvider = PhotoAccessProvider { access },
        )
        viewModel.refresh()
        runCurrent()

        access = PhotoAccess.DENIED
        viewModel.refresh()
        advanceUntilIdle()

        assertTrue(queryCancelled)
        assertEquals(PhotoAccess.DENIED, viewModel.uiState.value.access)
        assertTrue(viewModel.uiState.value.photos.isEmpty())
        assertFalse(viewModel.uiState.value.hasLoaded)
    }

    @Test
    fun accessRevokedDuringQueryBecomesPermissionError() = runTest {
        setMainDispatcher()
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository { throw SecurityException("revoked") },
            photoAccessProvider = PhotoAccessProvider { PhotoAccess.PARTIAL },
        )

        viewModel.refresh()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(PhotoAccess.DENIED, state.access)
        assertEquals(GalleryError.PERMISSION_CHANGED, state.error)
        assertFalse(state.isLoading)
    }

    @Test
    fun thumbnailSecurityFailureBecomesPermissionErrorWithoutAnotherQuery() = runTest {
        setMainDispatcher()
        var queryCount = 0
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository {
                queryCount++
                emptyList()
            },
            photoAccessProvider = PhotoAccessProvider { PhotoAccess.FULL },
        )
        viewModel.refresh()
        advanceUntilIdle()

        viewModel.onPhotoAccessFailure()
        advanceUntilIdle()

        assertEquals(1, queryCount)
        assertEquals(PhotoAccess.DENIED, viewModel.uiState.value.access)
        assertEquals(GalleryError.PERMISSION_CHANGED, viewModel.uiState.value.error)
    }

    @Test
    fun generalQueryFailureCanBeRetried() = runTest {
        setMainDispatcher()
        var queryCount = 0
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository {
                queryCount++
                if (queryCount == 1) error("query failed") else emptyList()
            },
            photoAccessProvider = PhotoAccessProvider { PhotoAccess.FULL },
        )

        viewModel.refresh()
        advanceUntilIdle()
        assertEquals(GalleryError.LOAD_FAILED, viewModel.uiState.value.error)

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(2, queryCount)
        assertNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.hasLoaded)
    }

    @Test
    fun consecutiveRefreshAndPermissionResumeDuplicateUseOneQuery() = runTest {
        setMainDispatcher()
        val queryResult = CompletableDeferred<List<PhotoSummary>>()
        var queryCount = 0
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository {
                queryCount++
                queryResult.await()
            },
            photoAccessProvider = PhotoAccessProvider { PhotoAccess.FULL },
        )

        viewModel.refresh()
        viewModel.refresh()
        runCurrent()

        assertEquals(1, queryCount)
        queryResult.complete(emptyList())
        advanceUntilIdle()
    }

    @Test
    fun accessChangedWhileQueryReturnsDoesNotPublishStaleResult() = runTest {
        setMainDispatcher()
        var access = PhotoAccess.FULL
        var queryCount = 0
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository {
                queryCount++
                if (queryCount == 1) {
                    access = PhotoAccess.PARTIAL
                    emptyList()
                } else {
                    emptyList()
                }
            },
            photoAccessProvider = PhotoAccessProvider { access },
        )

        viewModel.refresh()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(2, queryCount)
        assertEquals(PhotoAccess.PARTIAL, state.access)
        assertTrue(state.photos.isEmpty())
    }

    private fun TestScope.setMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    }
}
