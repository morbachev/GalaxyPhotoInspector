package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.analysis.FolderAnalysisEngine
import com.morbee.galaxyphotoinspector.domain.analysis.InMemoryAnalysisCache
import com.morbee.galaxyphotoinspector.domain.analysis.PhotoContentAnalyzer
import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationAccess
import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationStore
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyExecutor
import com.morbee.galaxyphotoinspector.data.copy.CopyTreeRelation
import com.morbee.galaxyphotoinspector.data.copy.CopyTreeRelationValidator
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyPlan
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyResult
import com.morbee.galaxyphotoinspector.data.deletion.CurrentPhotoIdentity
import com.morbee.galaxyphotoinspector.data.deletion.DeletionSelectionSnapshot
import com.morbee.galaxyphotoinspector.data.deletion.FinalizedPhotoDeletion
import com.morbee.galaxyphotoinspector.data.deletion.DeletionPreparationResult
import com.morbee.galaxyphotoinspector.data.deletion.PhotoDeletionPreparer
import com.morbee.galaxyphotoinspector.data.deletion.PreparedPhotoDeletion
import com.morbee.galaxyphotoinspector.data.move.PhotoMoveOutcome
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.FolderAccess
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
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
            repository = PhotoTreeRepository { _, _ -> inspection(photos = listOf(first, second)) },
            cache = InMemoryAnalysisCache(inspection(photos = listOf(first, second))),
            store = FakeFolderSelectionStore(ACCESS),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()

        viewModel.togglePhotoSelection(second)

        assertEquals(setOf(second.documentId), viewModel.uiState.value.selectedPhotoIds)
        assertEquals(listOf(second.documentId), viewModel.beginDeletion()?.photos?.map { it.documentId })

        viewModel.cancelPreparedDeletion()
        viewModel.togglePhotoSelection(second)
        assertTrue(viewModel.uiState.value.selectedPhotoIds.isEmpty())
    }

    @Test
    fun startingAnAnalysisClearsStaleDeletionSelection() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(photos = listOf(selected)) },
            cache = InMemoryAnalysisCache(inspection(photos = listOf(selected))),
            store = FakeFolderSelectionStore(ACCESS),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.togglePhotoSelection(selected)

        viewModel.update()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.selectedPhotoIds.isEmpty())
    }

    @Test
    fun cachedResultsCannotBeSelectedOrUsedToBeginDeletion() = runTest {
        setMainDispatcher()
        val cached = photo("cached")
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(photos = listOf(cached)) },
            cache = InMemoryAnalysisCache(inspection(photos = listOf(cached))),
            store = FakeFolderSelectionStore(ACCESS),
        )

        viewModel.initialize()
        advanceUntilIdle()
        viewModel.togglePhotoSelection(cached)

        assertEquals(AnalysisResultOrigin.CACHE_ONLY, viewModel.uiState.value.analysisResultOrigin)
        assertTrue(viewModel.uiState.value.selectedPhotoIds.isEmpty())
        assertNull(viewModel.beginDeletion())
    }

    @Test
    fun selectionCannotBeRemovedOrExpandedWhileDeletionIsPreparing() = runTest {
        setMainDispatcher()
        val first = photo("first")
        val second = photo("second")
        val viewModel = currentViewModel(first, second)

        viewModel.togglePhotoSelection(first)
        val transaction = viewModel.beginDeletion()
        viewModel.togglePhotoSelection(first)
        viewModel.togglePhotoSelection(second)
        viewModel.clearPhotoSelection()

        assertNotNull(transaction)
        assertEquals(setOf(first.documentId), viewModel.uiState.value.selectedPhotoIds)
        assertEquals(listOf(first.documentId), transaction?.photos?.map { it.documentId })
        assertEquals(DeletionPhase.PREPARING, viewModel.uiState.value.deletionPhase)
    }

    @Test
    fun generationOrTokenMismatchCannotAuthorizeOsRequest() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        val viewModel = currentViewModel(selected)
        viewModel.togglePhotoSelection(selected)
        val transaction = requireNotNull(viewModel.beginDeletion())
        val target = currentIdentity(transaction)
        val prepared = PreparedPhotoDeletion(
            transaction,
            transaction,
            listOf(target),
            resolvedSummary(transaction.photos.size),
        )
        assertTrue(viewModel.acceptPreparedDeletion(prepared))
        assertTrue(viewModel.beginFinalDeletionValidation(prepared))
        val mismatched = DeletionSelectionSnapshot(
            token = transaction.token + 1L,
            selectionGeneration = transaction.selectionGeneration + 1L,
            selectedTreeUri = transaction.selectedTreeUri,
            photos = transaction.photos,
        )

        val authorization = viewModel.authorizeOsDeleteRequest(
            FinalizedPhotoDeletion(mismatched, listOf(target))
        )

        assertNull(authorization)
        assertEquals(DeletionPhase.IDLE, viewModel.uiState.value.deletionPhase)
    }

    @Test
    fun osConfirmationCancellationKeepsSelectionAndClearsPendingTransaction() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        val viewModel = currentViewModel(selected)
        viewModel.togglePhotoSelection(selected)
        val transaction = requireNotNull(viewModel.beginDeletion())
        val target = currentIdentity(transaction)
        val prepared = PreparedPhotoDeletion(
            transaction,
            transaction,
            listOf(target),
            resolvedSummary(transaction.photos.size),
        )
        assertTrue(viewModel.acceptPreparedDeletion(prepared))
        assertTrue(viewModel.beginFinalDeletionValidation(prepared))
        assertNotNull(
            viewModel.authorizeOsDeleteRequest(FinalizedPhotoDeletion(transaction, listOf(target)))
        )

        viewModel.onDeleteRequestResult(osConfirmed = false)

        assertEquals(setOf(selected.documentId), viewModel.uiState.value.selectedPhotoIds)
        assertEquals(DeletionPhase.IDLE, viewModel.uiState.value.deletionPhase)
        assertEquals(DeletionOutcome.CANCELLED, viewModel.uiState.value.deletionOutcome)
    }

    @Test
    fun processRecreationDoesNotRestoreOrResendPreparedDeletion() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        val cache = InMemoryAnalysisCache()
        val store = FakeFolderSelectionStore(ACCESS)
        val oldViewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(photos = listOf(selected)) },
            cache = cache,
            store = store,
        )
        oldViewModel.initialize()
        advanceUntilIdle()
        oldViewModel.update()
        advanceUntilIdle()
        oldViewModel.togglePhotoSelection(selected)
        assertNotNull(oldViewModel.beginDeletion())

        val recreatedViewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> error("must not rescan") },
            cache = cache,
            store = store,
        )
        recreatedViewModel.onDeletionUiAttached()
        recreatedViewModel.initialize()
        advanceUntilIdle()

        assertEquals(DeletionPhase.IDLE, recreatedViewModel.uiState.value.deletionPhase)
        assertEquals(AnalysisResultOrigin.CACHE_ONLY, recreatedViewModel.uiState.value.analysisResultOrigin)
        assertTrue(recreatedViewModel.uiState.value.selectedPhotoIds.isEmpty())
        assertNull(recreatedViewModel.beginDeletion())
    }

    @Test
    fun activityRecreationDiscardsPreparationButNeverResendsIt() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        val viewModel = currentViewModel(selected)
        viewModel.onDeletionUiAttached()
        viewModel.togglePhotoSelection(selected)
        assertNotNull(viewModel.beginDeletion())

        viewModel.onDeletionUiAttached()

        assertEquals(DeletionPhase.IDLE, viewModel.uiState.value.deletionPhase)
        assertEquals(setOf(selected.documentId), viewModel.uiState.value.selectedPhotoIds)
    }

    @Test
    fun unknownMotionPhotoIsNeverIncludedInCopyPlan() = runTest {
        setMainDispatcher()
        val unknown = photo("unknown").copy(motionPhotoStatus = MotionPhotoStatus.UNKNOWN)
        val motion = photo("motion").copy(motionPhotoStatus = MotionPhotoStatus.MOTION)
        var executedPlan: PhotoCopyPlan? = null
        val destinationStore = FakeCopyDestinationStore(DESTINATION)
        val executor = PhotoCopyExecutor { plan, _ ->
            executedPlan = plan
            successfulCopyResult(plan)
        }
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(unknown, motion)) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = destinationStore,
            copyExecutor = executor,
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()

        viewModel.requestMotionPhotoCopy()
        assertEquals(listOf(motion.documentId), viewModel.uiState.value.pendingCopyPlan?.photos?.map { it.documentId })
        viewModel.confirmCopy()
        advanceUntilIdle()

        assertEquals(listOf(motion.documentId), executedPlan?.photos?.map { it.documentId })
        assertFalse(executedPlan?.photos.orEmpty().any { it.documentId == unknown.documentId })
    }

    @Test
    fun visibleSelectionUsesSharedIdentitySetAndIncrementalByteSummary() = runTest {
        setMainDispatcher()
        val first = photo("first").copy(sizeBytes = 10L)
        val second = photo("second").copy(sizeBytes = 20L)
        val third = photo("third").copy(sizeBytes = 30L)
        val viewModel = currentViewModel(first, second, third)

        viewModel.selectVisiblePhotos(listOf(first, second))

        assertEquals(setOf(first.documentId, second.documentId), viewModel.uiState.value.selectedPhotoIds)
        assertEquals(30L, viewModel.uiState.value.selectedPhotoBytes)

        viewModel.deselectVisiblePhotos(setOf(first.documentId, third.documentId))

        assertEquals(setOf(second.documentId), viewModel.uiState.value.selectedPhotoIds)
        assertEquals(20L, viewModel.uiState.value.selectedPhotoBytes)
    }

    @Test
    fun viewerKeepsGridOrderAndSharesSelectionWithGridState() = runTest {
        setMainDispatcher()
        val first = photo("first")
        val second = photo("second")
        val third = photo("third")
        val viewModel = currentViewModel(first, second, third)
        val gridOrder = listOf(third, first, second)

        assertTrue(viewModel.openPhotoViewer(PhotoViewerOrigin.MANUAL, gridOrder, first))
        assertEquals(1, viewModel.uiState.value.viewerSession?.currentPage)
        assertEquals(
            gridOrder.map(PhotoMetadata::documentId),
            viewModel.uiState.value.viewerSession?.photos?.map(PhotoMetadata::documentId),
        )

        viewModel.updateViewerPage(2)
        viewModel.togglePhotoSelection(second)

        assertEquals(second.documentId, viewModel.uiState.value.viewerSession?.currentPhoto?.documentId)
        assertEquals(setOf(second.documentId), viewModel.uiState.value.selectedPhotoIds)
    }

    @Test
    fun selectedCopyPlanContainsOnlySelectedPhotosStillVisibleAtRequestTime() = runTest {
        setMainDispatcher()
        val photos = List(100) { photo("photo-$it") }
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(photos) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        val selected = listOf(photos[2], photos[17], photos[41], photos[99])
        viewModel.selectVisiblePhotos(selected)
        val visibleIds = photos.take(50).map(PhotoMetadata::documentId)

        viewModel.requestSelectedCompressionCopy(visibleIds)

        val plan = requireNotNull(viewModel.uiState.value.pendingCopyPlan)
        assertEquals(
            listOf("photo-2", "photo-17", "photo-41"),
            plan.photos.map { it.documentId },
        )
        assertFalse(plan.photos.any { it.documentId == "photo-99" })

        viewModel.togglePhotoSelection(photos[2])
        assertSame(plan, viewModel.uiState.value.pendingCopyPlan)
        assertEquals(3, plan.photos.size)
    }

    @Test
    fun selectedMotionCopyExcludesUnknownEvenWhenExplicitlySelected() = runTest {
        setMainDispatcher()
        val motion = photo("motion").copy(motionPhotoStatus = MotionPhotoStatus.MOTION)
        val unknown = photo("unknown").copy(motionPhotoStatus = MotionPhotoStatus.UNKNOWN)
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(motion, unknown)) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.selectVisiblePhotos(listOf(motion, unknown))

        viewModel.requestSelectedMotionPhotoCopy(listOf(unknown.documentId, motion.documentId))

        assertEquals(
            listOf(motion.documentId),
            viewModel.uiState.value.pendingCopyPlan?.photos?.map { it.documentId },
        )
    }

    @Test
    fun tenThousandSelectedMetadataRowsRemainBoundedAndCannotBypassDeleteBatchLimit() = runTest {
        setMainDispatcher()
        val photos = List(MAX_PHOTO_SELECTION_ITEMS) { index ->
            photo("photo-$index").copy(sizeBytes = index.toLong())
        }
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(photos) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()

        viewModel.selectVisiblePhotos(photos)

        assertEquals(MAX_PHOTO_SELECTION_ITEMS, viewModel.uiState.value.selectedPhotoIds.size)
        assertEquals(photos.sumOf { it.sizeBytes ?: 0L }, viewModel.uiState.value.selectedPhotoBytes)
        assertFalse(viewModel.uiState.value.canDeleteSelection)
        assertNull(viewModel.beginDeletion())
    }

    @Test
    fun overlappingCopyDestinationIsRejectedBeforeItIsPersisted() = runTest {
        setMainDispatcher()
        val destinationStore = FakeCopyDestinationStore()
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection() },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = destinationStore,
            copyTreeValidator = CopyTreeRelationValidator { _, _, _ ->
                CopyTreeRelation.SOURCE_CONTAINS_DESTINATION
            },
        )
        viewModel.initialize()
        advanceUntilIdle()

        viewModel.selectCopyDestination(
            CopyDestinationAccess(
                TreeReference("content://selected/tree/nested"),
                "primary:DCIM/Work",
                "Work",
            )
        )
        advanceUntilIdle()

        assertNull(destinationStore.access)
        assertEquals(CopyError.DESTINATION_OVERLAPS_SOURCE, viewModel.uiState.value.copyError)
    }

    @Test
    fun sourceSelectionIsAlwaysStoredAndExposedAsReadOnly() = runTest {
        setMainDispatcher()
        val store = FakeFolderSelectionStore()
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection() },
            cache = InMemoryAnalysisCache(),
            store = store,
        )
        viewModel.initialize()

        viewModel.selectFolder(ACCESS.copy(canWrite = true))
        advanceUntilIdle()

        assertFalse(requireNotNull(store.access).canWrite)
        assertFalse(requireNotNull(viewModel.uiState.value.folderAccess).canWrite)
    }

    @Test
    fun processRecreationNeverRestoresOrStartsPreparedCopy() = runTest {
        setMainDispatcher()
        val motion = photo("motion").copy(motionPhotoStatus = MotionPhotoStatus.MOTION)
        val cache = InMemoryAnalysisCache()
        val sourceStore = FakeFolderSelectionStore(ACCESS)
        val destinationStore = FakeCopyDestinationStore(DESTINATION)
        val oldViewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(motion)) },
            cache = cache,
            store = sourceStore,
            destinationStore = destinationStore,
        )
        oldViewModel.initialize()
        advanceUntilIdle()
        oldViewModel.update()
        advanceUntilIdle()
        oldViewModel.requestMotionPhotoCopy()
        assertEquals(CopyPhase.AWAITING_CONFIRMATION, oldViewModel.uiState.value.copyPhase)

        var copyExecutions = 0
        val recreatedViewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> error("must not rescan") },
            cache = cache,
            store = sourceStore,
            destinationStore = destinationStore,
            copyExecutor = PhotoCopyExecutor { plan, _ ->
                copyExecutions++
                successfulCopyResult(plan)
            },
        )
        recreatedViewModel.initialize()
        advanceUntilIdle()

        assertEquals(CopyPhase.IDLE, recreatedViewModel.uiState.value.copyPhase)
        assertNull(recreatedViewModel.uiState.value.pendingCopyPlan)
        assertEquals(AnalysisResultOrigin.CACHE_ONLY, recreatedViewModel.uiState.value.analysisResultOrigin)
        assertEquals(0, copyExecutions)
    }

    @Test
    fun selectedMotionMoveExcludesUnknownAndLocksItsImmutableSelection() = runTest {
        setMainDispatcher()
        val motion = photo("motion").copy(motionPhotoStatus = MotionPhotoStatus.MOTION)
        val unknown = photo("unknown").copy(motionPhotoStatus = MotionPhotoStatus.UNKNOWN)
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(motion, unknown)) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.selectVisiblePhotos(listOf(motion, unknown))

        viewModel.requestSelectedMotionPhotoMove(listOf(unknown.documentId, motion.documentId))
        val plan = requireNotNull(viewModel.uiState.value.pendingMovePlan)
        viewModel.togglePhotoSelection(motion)
        viewModel.togglePhotoSelection(unknown)

        assertEquals(listOf(motion.documentId), plan.copyPlan.photos.map { it.documentId })
        assertEquals(setOf(motion.documentId, unknown.documentId), viewModel.uiState.value.selectedPhotoIds)
        assertEquals(MovePhase.AWAITING_CONFIRMATION, viewModel.uiState.value.movePhase)
    }

    @Test
    fun partialMovePreparesDeletionOnlyForVerifiedCopySuccesses() = runTest {
        setMainDispatcher()
        val first = photo("first")
        val failed = photo("failed")
        var deletionSelection: DeletionSelectionSnapshot? = null
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(first, failed)) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
            copyExecutor = PhotoCopyExecutor { plan, _ ->
                PhotoCopyResult(
                    category = plan.category,
                    destinationName = plan.destination.displayName,
                    total = 2,
                    succeeded = 1,
                    failed = 1,
                    skipped = 0,
                    collisionRenamed = 0,
                    cancelled = false,
                    issues = emptyList(),
                    omittedIssueCount = 0,
                    successfulSourcePhotos = listOf(plan.photos.first()),
                    verifiedCopyReceipts = listOf(copyReceipt(plan.photos.first())),
                )
            },
            deletionPreparer = PhotoDeletionPreparer { selection ->
                deletionSelection = selection
                preparedDeletionResult(selection)
            },
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.selectVisiblePhotos(listOf(first, failed))
        viewModel.requestSelectedPhotoMove(listOf(first.documentId, failed.documentId))

        viewModel.confirmMove()
        advanceUntilIdle()

        assertEquals(listOf(first.documentId), deletionSelection?.photos?.map { it.documentId })
        assertFalse(deletionSelection?.photos.orEmpty().any { it.documentId == failed.documentId })
        assertEquals(MovePhase.AWAITING_APP_CONFIRMATION, viewModel.uiState.value.movePhase)
        assertEquals(DeletionPhase.AWAITING_APP_CONFIRMATION, viewModel.uiState.value.deletionPhase)
    }

    @Test
    fun threeVerifiedCopiesProduceExactlyThreeDeletionCandidates() = runTest {
        setMainDispatcher()
        val photos = listOf(photo("one"), photo("two"), photo("three"))
        var deletionSelection: DeletionSelectionSnapshot? = null
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(photos) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
            deletionPreparer = PhotoDeletionPreparer { selection ->
                deletionSelection = selection
                preparedDeletionResult(selection)
            },
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.selectVisiblePhotos(photos)
        viewModel.requestSelectedPhotoMove(photos.map(PhotoMetadata::documentId))

        viewModel.confirmMove()
        advanceUntilIdle()

        assertEquals(photos.map(PhotoMetadata::documentId),
            deletionSelection?.photos?.map { it.documentId })
    }

    @Test
    fun movePlanNeverIncludesSelectedPhotosHiddenByCurrentView() = runTest {
        setMainDispatcher()
        val visible = listOf(photo("visible-one"), photo("visible-two"))
        val hidden = photo("hidden")
        val all = visible + hidden
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(all) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.selectVisiblePhotos(all)

        viewModel.requestSelectedPhotoMove(visible.map(PhotoMetadata::documentId))

        assertEquals(
            visible.map(PhotoMetadata::documentId),
            viewModel.uiState.value.pendingMovePlan?.copyPlan?.photos?.map { it.documentId },
        )
        assertFalse(
            viewModel.uiState.value.pendingMovePlan?.copyPlan?.photos.orEmpty()
                .any { it.documentId == hidden.documentId }
        )
    }

    @Test
    fun hashVerificationFailureNeverPreparesDeletion() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        var deletionPreparations = 0
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(selected)) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
            copyExecutor = PhotoCopyExecutor { plan, _ ->
                successfulCopyResult(plan).copy(
                    succeeded = 0,
                    failed = 1,
                    successfulSourcePhotos = emptyList(),
                )
            },
            deletionPreparer = PhotoDeletionPreparer { selection ->
                deletionPreparations++
                preparedDeletionResult(selection)
            },
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.togglePhotoSelection(selected)
        viewModel.requestSelectedPhotoMove(listOf(selected.documentId))

        viewModel.confirmMove()
        advanceUntilIdle()

        assertEquals(0, deletionPreparations)
        assertEquals(PhotoMoveOutcome.COPY_FAILED, viewModel.uiState.value.moveResult?.outcome)
        assertEquals(setOf(selected.documentId), viewModel.uiState.value.selectedPhotoIds)
    }

    @Test
    fun staleSourceAfterCopyFailsClosedAndRetainsOriginals() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(selected)) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
            deletionPreparer = PhotoDeletionPreparer {
                DeletionPreparationResult.StaleOrUnverifiable
            },
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.togglePhotoSelection(selected)
        viewModel.requestSelectedPhotoMove(listOf(selected.documentId))

        viewModel.confirmMove()
        advanceUntilIdle()

        assertEquals(PhotoMoveOutcome.COPIES_CREATED_ORIGINALS_RETAINED,
            viewModel.uiState.value.moveResult?.outcome)
        assertEquals(AnalysisResultOrigin.CACHE_ONLY, viewModel.uiState.value.analysisResultOrigin)
        assertTrue(viewModel.uiState.value.selectedPhotoIds.isEmpty())
    }

    @Test
    fun osCancellationAfterVerifiedCopyKeepsCopiesAndOriginalSelection() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(selected)) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.togglePhotoSelection(selected)
        viewModel.requestSelectedPhotoMove(listOf(selected.documentId))
        viewModel.confirmMove()
        advanceUntilIdle()
        val prepared = requireNotNull(viewModel.uiState.value.preparedDeletion)
        assertTrue(viewModel.beginFinalDeletionValidation(prepared))
        assertNotNull(
            viewModel.authorizeOsDeleteRequest(
                FinalizedPhotoDeletion(prepared.selection, prepared.verifiedTargets)
            )
        )

        viewModel.onDeleteRequestResult(osConfirmed = false)

        assertEquals(setOf(selected.documentId), viewModel.uiState.value.selectedPhotoIds)
        assertEquals(PhotoMoveOutcome.COPIES_CREATED_ORIGINALS_RETAINED,
            viewModel.uiState.value.moveResult?.outcome)
        assertEquals(MovePhase.IDLE, viewModel.uiState.value.movePhase)
        assertEquals(DeletionPhase.IDLE, viewModel.uiState.value.deletionPhase)
    }

    @Test
    fun cancelledMoveNeverPreparesOriginalDeletion() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        var deletionPreparations = 0
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(selected)) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
            destinationStore = FakeCopyDestinationStore(DESTINATION),
            copyExecutor = PhotoCopyExecutor { plan, _ ->
                successfulCopyResult(plan).copy(cancelled = true)
            },
            deletionPreparer = PhotoDeletionPreparer { selection ->
                deletionPreparations++
                preparedDeletionResult(selection)
            },
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        viewModel.togglePhotoSelection(selected)
        viewModel.requestSelectedPhotoMove(listOf(selected.documentId))

        viewModel.confirmMove()
        advanceUntilIdle()

        assertEquals(0, deletionPreparations)
        assertEquals(PhotoMoveOutcome.COPIES_CREATED_ORIGINALS_RETAINED,
            viewModel.uiState.value.moveResult?.outcome)
        assertEquals(setOf(selected.documentId), viewModel.uiState.value.selectedPhotoIds)
    }

    @Test
    fun recreatedViewModelNeverRestoresOrStartsMove() = runTest {
        setMainDispatcher()
        val selected = photo("selected")
        val cache = InMemoryAnalysisCache()
        val sourceStore = FakeFolderSelectionStore(ACCESS)
        val destinationStore = FakeCopyDestinationStore(DESTINATION)
        val old = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(listOf(selected)) },
            cache = cache,
            store = sourceStore,
            destinationStore = destinationStore,
        )
        old.initialize()
        advanceUntilIdle()
        old.update()
        advanceUntilIdle()
        old.togglePhotoSelection(selected)
        old.requestSelectedPhotoMove(listOf(selected.documentId))
        assertEquals(MovePhase.AWAITING_CONFIRMATION, old.uiState.value.movePhase)
        var copyExecutions = 0

        val recreated = viewModel(
            repository = PhotoTreeRepository { _, _ -> error("must not rescan") },
            cache = cache,
            store = sourceStore,
            destinationStore = destinationStore,
            copyExecutor = PhotoCopyExecutor { plan, _ ->
                copyExecutions++
                successfulCopyResult(plan)
            },
        )
        recreated.initialize()
        advanceUntilIdle()

        assertEquals(MovePhase.IDLE, recreated.uiState.value.movePhase)
        assertNull(recreated.uiState.value.pendingMovePlan)
        assertEquals(0, copyExecutions)
    }

    private suspend fun TestScope.currentViewModel(
        vararg photos: PhotoMetadata,
    ): GalleryViewModel {
        val viewModel = viewModel(
            repository = PhotoTreeRepository { _, _ -> inspection(photos = photos.toList()) },
            cache = InMemoryAnalysisCache(),
            store = FakeFolderSelectionStore(ACCESS),
        )
        viewModel.initialize()
        advanceUntilIdle()
        viewModel.update()
        advanceUntilIdle()
        return viewModel
    }

    private fun TestScope.viewModel(
        repository: PhotoTreeRepository,
        cache: InMemoryAnalysisCache,
        store: FakeFolderSelectionStore,
        analyzer: PhotoContentAnalyzer = PhotoContentAnalyzer { photo, _ -> photo },
        destinationStore: FakeCopyDestinationStore = FakeCopyDestinationStore(),
        copyExecutor: PhotoCopyExecutor = PhotoCopyExecutor { plan, _ ->
            successfulCopyResult(plan)
        },
        copyTreeValidator: CopyTreeRelationValidator = CopyTreeRelationValidator { _, _, _ ->
            CopyTreeRelation.DISJOINT
        },
        deletionPreparer: PhotoDeletionPreparer = successfulDeletionPreparer(),
    ): GalleryViewModel = GalleryViewModel(
        analysisEngine = FolderAnalysisEngine(
            photoTreeRepository = repository,
            photoContentAnalyzer = analyzer,
            analysisCache = cache,
            cpuDispatcher = StandardTestDispatcher(testScheduler),
            clock = { 999L },
        ),
        folderSelectionStore = store,
        copyDestinationStore = destinationStore,
        photoCopyExecutor = copyExecutor,
        copyTreeRelationValidator = copyTreeValidator,
        photoDeletionPreparer = deletionPreparer,
        currentDevice = DeviceIdentity("samsung", "SM-S938B"),
    )

    private fun TestScope.setMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    }
}

private class FakeCopyDestinationStore(
    var access: CopyDestinationAccess? = null,
) : CopyDestinationStore {
    override fun current(): CopyDestinationAccess? = access

    override fun persist(access: CopyDestinationAccess) {
        this.access = access
    }

    override fun clear() {
        access = null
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
    lastModifiedMillis = 1_700_000_000_000L,
)

private fun currentIdentity(selection: DeletionSelectionSnapshot): CurrentPhotoIdentity {
    val photo = selection.photos.single()
    return CurrentPhotoIdentity(
        documentId = photo.documentId,
        documentUri = photo.documentUri,
        displayName = photo.displayName,
        mimeType = photo.mimeType,
        sizeBytes = photo.sizeBytes,
        lastModifiedMillis = photo.lastModifiedMillis,
        mediaUri = "content://media/external/images/media/1",
        mediaStoreVolume = "external",
        mediaStoreId = 1L,
    )
}

private val TREE = TreeReference("content://selected/tree/root")
private fun successfulCopyResult(plan: PhotoCopyPlan) = PhotoCopyResult(
    category = plan.category,
    destinationName = plan.destination.displayName,
    total = plan.photos.size,
    succeeded = plan.photos.size,
    failed = 0,
    skipped = 0,
    collisionRenamed = 0,
    cancelled = false,
    issues = emptyList(),
    omittedIssueCount = 0,
    successfulSourcePhotos = plan.photos,
    verifiedCopyReceipts = plan.photos.map(::copyReceipt),
)

private fun successfulDeletionPreparer() = PhotoDeletionPreparer { selection ->
    preparedDeletionResult(selection)
}

private fun preparedDeletionResult(selection: DeletionSelectionSnapshot) =
    DeletionPreparationResult.Ready(
        PreparedPhotoDeletion(
            selection,
            selection,
            selection.photos.mapIndexed { index, photo ->
                CurrentPhotoIdentity(
                    documentId = photo.documentId,
                    documentUri = photo.documentUri,
                    displayName = photo.displayName,
                    mimeType = photo.mimeType,
                    sizeBytes = photo.sizeBytes,
                    lastModifiedMillis = photo.lastModifiedMillis,
                    mediaUri = "content://media/external/images/media/${index + 1}",
                    mediaStoreVolume = "external",
                    mediaStoreId = index + 1L,
                )
            },
            resolvedSummary(selection.photos.size),
        )
    )

private fun copyReceipt(photo: com.morbee.galaxyphotoinspector.data.copy.CopyPhotoSnapshot) =
    com.morbee.galaxyphotoinspector.data.copy.VerifiedCopyReceipt(
        source = photo,
        sourceSha256 = "a".repeat(64),
        destinationSha256 = "a".repeat(64),
    )

private fun resolvedSummary(count: Int) =
    com.morbee.galaxyphotoinspector.data.deletion.DeletionResolutionSummary(
        selectedCount = count,
        resolvedCount = count,
        unresolvedByStatus = emptyMap(),
        strategyCounts = mapOf(
            com.morbee.galaxyphotoinspector.data.deletion.MediaStoreResolutionStrategy
                .DIRECT_DOCUMENT_CONVERSION to count
        ),
        digestMatchedCount = 0,
        candidateVolumes = setOf("external_primary"),
        matchingKeys = emptySet(),
    )

private val ACCESS = FolderAccess(TREE, canWrite = false, documentId = "primary:DCIM")
private val DESTINATION = CopyDestinationAccess(
    TreeReference("content://selected/tree/work"),
    "primary:Pictures/InspectorWork",
    "InspectorWork",
)
