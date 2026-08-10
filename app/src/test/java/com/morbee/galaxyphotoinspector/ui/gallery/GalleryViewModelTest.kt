package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.PhotoAccess
import com.morbee.galaxyphotoinspector.domain.permission.PhotoAccessProvider
import com.morbee.galaxyphotoinspector.domain.repository.PhotoRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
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
    fun fullAccessLoadsMediaStorePhotos() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository { emptyList() },
            photoAccessProvider = PhotoAccessProvider { PhotoAccess.FULL },
        )

        viewModel.refresh()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(PhotoAccess.FULL, state.access)
        assertTrue(state.hasLoaded)
        assertFalse(state.isLoading)
        assertTrue(state.photos.isEmpty())
        assertNull(state.error)
    }

    @Test
    fun revokedAccessBecomesPermissionError() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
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
    fun mediaStoreFailureCanBeRetried() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = GalleryViewModel(
            photoRepository = PhotoRepository { error("query failed") },
            photoAccessProvider = PhotoAccessProvider { PhotoAccess.FULL },
        )

        viewModel.refresh()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(GalleryError.LOAD_FAILED, state.error)
        assertTrue(state.hasLoaded)
        assertFalse(state.isLoading)
    }
}
