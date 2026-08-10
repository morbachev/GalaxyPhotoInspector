package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.repository.PhotoTreeRepository
import com.morbee.galaxyphotoinspector.domain.selection.FolderSelectionStore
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
    fun initialFolderNotSelectedNeverInspectsAnyPhotos() = runTest {
        setMainDispatcher()
        var repositoryWasCalled = false
        val viewModel = GalleryViewModel(
            photoTreeRepository = PhotoTreeRepository {
                repositoryWasCalled = true
                inspection()
            },
            folderSelectionStore = FakeFolderSelectionStore(),
        )

        viewModel.refresh()
        advanceUntilIdle()

        assertFalse(repositoryWasCalled)
        assertFalse(viewModel.uiState.value.isCheckingSelection)
        assertNull(viewModel.uiState.value.selectedTree)
        assertFalse(viewModel.uiState.value.hasInspected)
    }

    @Test
    fun persistedSelectionInspectsOnlyThatTreeAndPublishesCandidates() = runTest {
        setMainDispatcher()
        val selected = TreeReference("content://tree/selected")
        var inspectedTree: TreeReference? = null
        val viewModel = GalleryViewModel(
            photoTreeRepository = PhotoTreeRepository { tree ->
                inspectedTree = tree
                inspection(
                    photos = listOf(
                        photo("one", "photo.jpg", 100L),
                        photo("two", "photo (1).jpg", 100L),
                    )
                )
            },
            folderSelectionStore = FakeFolderSelectionStore(selected),
        )

        viewModel.refresh()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(selected, inspectedTree)
        assertEquals("Camera", state.selectedFolderName)
        assertEquals(2, state.photoCount)
        assertEquals(1, state.candidates.highConfidenceCandidates.size)
        assertTrue(state.hasInspected)
        assertNull(state.error)
    }

    @Test
    fun selectingFolderPersistsReadSelectionBeforeInspection() = runTest {
        setMainDispatcher()
        val selected = TreeReference("content://tree/new")
        val events = mutableListOf<String>()
        val store = FakeFolderSelectionStore(onPersist = { events += "persist" })
        val viewModel = GalleryViewModel(
            photoTreeRepository = PhotoTreeRepository {
                events += "inspect"
                inspection()
            },
            folderSelectionStore = store,
        )

        viewModel.selectFolder(selected)
        advanceUntilIdle()

        assertEquals(listOf("persist", "inspect"), events)
        assertEquals(selected, store.selection)
        assertEquals(selected, viewModel.uiState.value.selectedTree)
    }

    @Test
    fun consecutiveRefreshesDuringInspectionUseOneTreeQuery() = runTest {
        setMainDispatcher()
        val selected = TreeReference("content://tree/selected")
        val result = CompletableDeferred<FolderInspection>()
        var queryCount = 0
        val viewModel = GalleryViewModel(
            photoTreeRepository = PhotoTreeRepository {
                queryCount++
                result.await()
            },
            folderSelectionStore = FakeFolderSelectionStore(selected),
        )

        viewModel.refresh()
        viewModel.refresh()
        runCurrent()

        assertEquals(1, queryCount)
        result.complete(inspection())
        advanceUntilIdle()
    }

    @Test
    fun changingFolderCancelsOldInspectionAndDoesNotPublishStaleResult() = runTest {
        setMainDispatcher()
        val first = TreeReference("content://tree/first")
        val second = TreeReference("content://tree/second")
        var firstCancelled = false
        val store = FakeFolderSelectionStore(first)
        val viewModel = GalleryViewModel(
            photoTreeRepository = PhotoTreeRepository { tree ->
                if (tree == first) {
                    try {
                        awaitCancellation()
                    } finally {
                        firstCancelled = true
                    }
                }
                inspection(folderName = "Second")
            },
            folderSelectionStore = store,
        )
        viewModel.refresh()
        runCurrent()

        viewModel.selectFolder(second)
        advanceUntilIdle()

        assertTrue(firstCancelled)
        assertEquals(second, viewModel.uiState.value.selectedTree)
        assertEquals("Second", viewModel.uiState.value.selectedFolderName)
    }

    @Test
    fun revokedGrantClearsSelectionAndShowsAccessError() = runTest {
        setMainDispatcher()
        val store = FakeFolderSelectionStore(TreeReference("content://tree/revoked"))
        val viewModel = GalleryViewModel(
            photoTreeRepository = PhotoTreeRepository { throw SecurityException("revoked") },
            folderSelectionStore = store,
        )

        viewModel.refresh()
        advanceUntilIdle()

        assertTrue(store.clearWasCalled)
        assertNull(viewModel.uiState.value.selectedTree)
        assertEquals(GalleryError.ACCESS_LOST, viewModel.uiState.value.error)
    }

    @Test
    fun generalFailureCanBeRetried() = runTest {
        setMainDispatcher()
        val selected = TreeReference("content://tree/selected")
        var queryCount = 0
        val viewModel = GalleryViewModel(
            photoTreeRepository = PhotoTreeRepository {
                queryCount++
                if (queryCount == 1) error("query failed") else inspection()
            },
            folderSelectionStore = FakeFolderSelectionStore(selected),
        )

        viewModel.refresh()
        advanceUntilIdle()
        assertEquals(GalleryError.SCAN_FAILED, viewModel.uiState.value.error)

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(2, queryCount)
        assertNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.hasInspected)
    }

    private fun TestScope.setMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    }
}

private class FakeFolderSelectionStore(
    var selection: TreeReference? = null,
    private val onPersist: () -> Unit = {},
) : FolderSelectionStore {
    var clearWasCalled = false

    override fun current(): TreeReference? = selection

    override fun persist(tree: TreeReference) {
        onPersist()
        selection = tree
    }

    override fun clear() {
        clearWasCalled = true
        selection = null
    }
}

private fun inspection(
    folderName: String = "Camera",
    photos: List<PhotoMetadata> = emptyList(),
) = FolderInspection(folderName, photos)

private fun photo(id: String, name: String, size: Long?) = PhotoMetadata(
    documentId = id,
    displayName = name,
    relativePath = name,
    mimeType = "image/jpeg",
    sizeBytes = size,
    lastModifiedMillis = null,
)
