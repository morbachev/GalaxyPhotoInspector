package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.analysis.FolderAnalysisEngine
import com.morbee.galaxyphotoinspector.domain.analysis.InMemoryAnalysisCache
import com.morbee.galaxyphotoinspector.domain.analysis.PhotoContentAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.FolderAccess
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.repository.PhotoTreeRepository
import com.morbee.galaxyphotoinspector.domain.selection.FolderSelectionStore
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
    fun initialFolderNotSelectedDoesNotLoadCacheOrInspectStorage() = runTest {
        setMainDispatcher()
        var repositoryCalls = 0
        val cache = InMemoryAnalysisCache()
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ ->
                repositoryCalls++
                inspection()
            },
            cache = cache,
            store = FakeFolderSelectionStore(),
        )

        viewModel.initialize()
        advanceUntilIdle()

        assertEquals(0, repositoryCalls)
        assertNull(viewModel.uiState.value.folderAccess)
        assertFalse(viewModel.uiState.value.isInitializing)
    }

    @Test
    fun appStartDisplaysCachedResultWithoutRescanning() = runTest {
        setMainDispatcher()
        var repositoryCalls = 0
        val cached = inspection(photos = listOf(photo("cached")), analyzedAt = 123L)
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ ->
                repositoryCalls++
                error("must not rescan")
            },
            cache = InMemoryAnalysisCache(cached),
            store = FakeFolderSelectionStore(ACCESS),
        )

        viewModel.initialize()
        viewModel.initialize()
        advanceUntilIdle()

        assertEquals(0, repositoryCalls)
        assertEquals(123L, viewModel.uiState.value.snapshot?.inspection?.analyzedAtMillis)
        assertFalse(viewModel.uiState.value.isAnalyzing)
    }

    @Test
    fun savedFolderWithoutCacheWaitsForExplicitUpdate() = runTest {
        setMainDispatcher()
        var repositoryCalls = 0
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ ->
                repositoryCalls++
                inspection()
            },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
        )

        viewModel.initialize()
        advanceUntilIdle()
        assertEquals(0, repositoryCalls)
        assertNull(viewModel.uiState.value.snapshot)

        viewModel.update()
        advanceUntilIdle()
        assertEquals(1, repositoryCalls)
        assertTrue(viewModel.uiState.value.snapshot != null)
    }

    @Test
    fun selectingNewFolderPersistsClearsOldCacheAndAutomaticallyAnalyzes() = runTest {
        setMainDispatcher()
        val events = mutableListOf<String>()
        val cache = object : InMemoryAnalysisCache(inspection()) {
            override suspend fun clear() {
                events += "clear-cache"
                super.clear()
            }
        }
        val store = FakeFolderSelectionStore(onPersist = { events += "persist" })
        val viewModel = viewModel(
            repository = PhotoTreeRepository { tree, _ ->
                events += "inspect:${tree.value}"
                inspection()
            },
            cache = cache,
            store = store,
        )

        viewModel.selectFolder(ACCESS)
        advanceUntilIdle()

        assertEquals(
            listOf("persist", "clear-cache", "inspect:${TREE.value}"),
            events.take(3),
        )
        assertEquals(ACCESS, store.access)
        assertTrue(viewModel.uiState.value.snapshot != null)
    }

    @Test
    fun cancelledUpdateKeepsPreviousCachedResult() = runTest {
        setMainDispatcher()
        val cached = inspection(photos = listOf(photo("cached")), analyzedAt = 123L)
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> awaitCancellation() },
            cache = InMemoryAnalysisCache(cached),
            store = FakeFolderSelectionStore(ACCESS),
        )
        viewModel.initialize()
        advanceUntilIdle()

        viewModel.update()
        runCurrent()
        viewModel.cancelAnalysis()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.wasCancelled)
        assertFalse(state.isAnalyzing)
        assertEquals(123L, state.snapshot?.inspection?.analyzedAtMillis)
    }

    @Test
    fun rootSecurityFailureRevokesSelectionButIndividualFilesAreHandledByEngine() = runTest {
        setMainDispatcher()
        val store = FakeFolderSelectionStore(ACCESS)
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> throw SecurityException("revoked") },
            cache = InMemoryAnalysisCache(),
            store = store,
        )

        viewModel.update()
        advanceUntilIdle()

        assertTrue(store.clearWasCalled)
        assertNull(viewModel.uiState.value.folderAccess)
        assertEquals(GalleryError.ACCESS_LOST, viewModel.uiState.value.error)
    }

    @Test
    fun deletionSelectionContainsOnlyPhotosExplicitlyCheckedByUser() = runTest {
        setMainDispatcher()
        val first = photo("first")
        val second = photo("second")
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection() },
            cache = InMemoryAnalysisCache(inspection(photos = listOf(first, second))),
            store = FakeFolderSelectionStore(ACCESS),
        )
        viewModel.initialize()
        advanceUntilIdle()

        viewModel.togglePhotoSelection(second)

        assertEquals(setOf(second.documentId), viewModel.uiState.value.selectedPhotoIds)
        assertEquals(listOf(second), viewModel.selectedPhotosForDeletion())

        viewModel.togglePhotoSelection(second)
        assertTrue(viewModel.selectedPhotosForDeletion().isEmpty())
    }

    @Test
    fun startingAnAnalysisClearsStaleDeletionSelection() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection() },
            cache = InMemoryAnalysisCache(inspection(photos = listOf(selected))),
            store = FakeFolderSelectionStore(ACCESS),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.togglePhotoSelection(selected)

        viewModel.update()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.selectedPhotoIds.isEmpty())
        assertTrue(viewModel.selectedPhotosForDeletion().isEmpty())
    }

    private fun TestScope.viewModel(
        repository: PhotoTreeRepository,
        cache: InMemoryAnalysisCache,
        store: FakeFolderSelectionStore,
        analyzer: PhotoContentAnalyzer = PhotoContentAnalyzer { photo, _ -> photo },
    ): GalleryViewModel = GalleryViewModel(
        analysisEngine = FolderAnalysisEngine(
            photoTreeRepository = repository,
            photoContentAnalyzer = analyzer,
            analysisCache = cache,
            cpuDispatcher = StandardTestDispatcher(testScheduler),
            clock = { 999L },
        ),
        folderSelectionStore = store,
        currentDevice = DeviceIdentity("samsung", "SM-S938B"),
    )

    private fun TestScope.setMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    }
}

private open class FakeFolderSelectionStore(
    var access: FolderAccess? = null,
    private val onPersist: () -> Unit = {},
) : FolderSelectionStore {
    var clearWasCalled = false

    override fun current(): FolderAccess? = access

    override fun persist(access: FolderAccess) {
        onPersist()
        this.access = access
    }

    override fun clear() {
        clearWasCalled = true
        access = null
    }
}

private fun inspection(
    photos: List<PhotoMetadata> = emptyList(),
    analyzedAt: Long = 0L,
) = FolderInspection("Camera", photos, analyzedAtMillis = analyzedAt)

private fun photo(id: String) = PhotoMetadata(
    documentId = id,
    documentUri = "content://selected/document/$id",
    displayName = "$id.jpg",
    relativePath = "$id.jpg",
    mimeType = "image/jpeg",
    sizeBytes = 100L,
    lastModifiedMillis = null,
)

private val TREE = TreeReference("content://selected/tree/root")
private val ACCESS = FolderAccess(TREE, canWrite = true)
