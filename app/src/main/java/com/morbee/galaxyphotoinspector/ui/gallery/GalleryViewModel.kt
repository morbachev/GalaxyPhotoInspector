package com.morbee.galaxyphotoinspector.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.morbee.galaxyphotoinspector.data.copy.CompressionCopyCriteria
import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationAccess
import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationStore
import com.morbee.galaxyphotoinspector.data.copy.CopyTreeRelation
import com.morbee.galaxyphotoinspector.data.copy.CopyTreeRelationValidator
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyCancelledException
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyCategory
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyExecutor
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyPlan
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyResult
import com.morbee.galaxyphotoinspector.data.copy.newPhotoCopyPlan
import com.morbee.galaxyphotoinspector.data.deletion.DeletionRequestAuthorization
import com.morbee.galaxyphotoinspector.data.deletion.DeletionResolutionSummary
import com.morbee.galaxyphotoinspector.data.deletion.DeletionSelectionSnapshot
import com.morbee.galaxyphotoinspector.data.deletion.FinalizedPhotoDeletion
import com.morbee.galaxyphotoinspector.domain.analysis.FolderAnalysisEngine
import com.morbee.galaxyphotoinspector.data.deletion.MAX_DELETE_REQUEST_ITEMS
import com.morbee.galaxyphotoinspector.data.deletion.PreparedPhotoDeletion
import com.morbee.galaxyphotoinspector.data.deletion.PhotoDeletionPreparer
import com.morbee.galaxyphotoinspector.data.deletion.toDeletionSnapshot
import com.morbee.galaxyphotoinspector.data.move.PhotoMoveOutcome
import com.morbee.galaxyphotoinspector.data.move.PhotoMoveEligibilityVerifier
import com.morbee.galaxyphotoinspector.data.move.PhotoMovePlan
import com.morbee.galaxyphotoinspector.data.move.PhotoMoveResult
import com.morbee.galaxyphotoinspector.data.move.deletionSelectionFor
import com.morbee.galaxyphotoinspector.data.move.newPhotoMovePlan
import com.morbee.galaxyphotoinspector.domain.model.AnalysisProgress
import com.morbee.galaxyphotoinspector.domain.model.AnalysisSnapshot
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.FolderAccess
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.selection.FolderSelectionStore
import com.morbee.galaxyphotoinspector.domain.selection.LocalFolderRequiredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class GalleryViewModel(
    private val analysisEngine: FolderAnalysisEngine,
    private val folderSelectionStore: FolderSelectionStore,
    private val copyDestinationStore: CopyDestinationStore,
    private val photoCopyExecutor: PhotoCopyExecutor,
    private val copyTreeRelationValidator: CopyTreeRelationValidator,
    private val photoDeletionPreparer: PhotoDeletionPreparer,
    private val currentDevice: DeviceIdentity,
    private val photoMoveEligibilityVerifier: PhotoMoveEligibilityVerifier =
        PhotoMoveEligibilityVerifier { _, _ -> true },
) : ViewModel() {
    private val _uiState = MutableStateFlow(GalleryUiState())
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    private var initialized = false
    private var analysisJob: Job? = null
    private var requestGeneration = 0L
    private var selectionGeneration = 0L
    private var deletionTokenSequence = 0L
    private var copyTokenSequence = 0L
    private var moveTokenSequence = 0L
    private var copyDestinationValidationGeneration = 0L
    private var activeDeletion: ActiveDeletion? = null
    private var activeCopyPlan: PhotoCopyPlan? = null
    private var activeMove: ActiveMove? = null
    private var copyJob: Job? = null
    private var copyDestinationAccess: CopyDestinationAccess? = null
    private var deletionUiWasAttached = false
    private val selectedPhotos = LinkedHashMap<String, PhotoMetadata>()
    private var selectedPhotoBytes = 0L
    private var indexedSnapshot: AnalysisSnapshot? = null
    private var indexedPhotos: Map<String, PhotoMetadata> = emptyMap()

    fun initialize() {
        if (initialized) return
        initialized = true
        val access = currentAccessOrNull()
        copyDestinationAccess = null
        if (access == null) {
            moveToUnselected(error = null)
            return
        }
        loadCached(access)
        restoreCopyDestination(access)
    }

    /**
     * A recreated Activity must never resume preparation or resend an old request. An OS request
     * that is already visible remains pending so its one Activity result can still be consumed.
     */
    fun onDeletionUiAttached() {
        if (!deletionUiWasAttached) {
            deletionUiWasAttached = true
            return
        }
        if (_uiState.value.deletionPhase != DeletionPhase.AWAITING_OS_RESULT) {
            if (activeMove?.copyResult != null) {
                finishMoveWithoutDeletion(DeletionOutcome.FAILED, clearSelection = false)
            } else {
                discardDeletionSession(outcome = null, clearSelection = false)
            }
        }
    }

    fun selectFolder(access: FolderAccess) {
        if (_uiState.value.allMutatingControlsLocked) return
        // Even if a provider returns an unrequested transient WRITE flag, the analysis boundary
        // stores and exposes this source as read-only.
        val readOnlyAccess = access.copy(canWrite = false)
        clearCopyDestinationForSourceChange()
        try {
            folderSelectionStore.persist(readOnlyAccess)
        } catch (_: LocalFolderRequiredException) {
            _uiState.update { it.copy(error = GalleryError.LOCAL_FOLDER_REQUIRED) }
            return
        } catch (_: SecurityException) {
            _uiState.update { it.copy(error = GalleryError.ACCESS_LOST) }
            return
        } catch (_: Exception) {
            _uiState.update { it.copy(error = GalleryError.SCAN_FAILED) }
            return
        }
        startAnalysis(readOnlyAccess, selectionChanged = true)
    }

    fun update() {
        if (_uiState.value.allMutatingControlsLocked) return
        val access = currentAccessOrNull()
        if (access == null) {
            moveToUnselected(error = GalleryError.ACCESS_LOST)
            return
        }
        if (analysisJob?.isActive == true) return
        startAnalysis(access, selectionChanged = false)
    }

    fun cancelAnalysis() {
        analysisJob?.cancel()
    }

    fun togglePhotoSelection(photo: PhotoMetadata) {
        val state = _uiState.value
        if (!state.canSelectForDeletion) return
        val currentPhoto = currentPhotoIndex(state)[photo.documentId]
        if (currentPhoto != photo) return
        val removed = selectedPhotos.remove(photo.documentId)
        if (removed == null) {
            if (selectedPhotos.size >= MAX_PHOTO_SELECTION_ITEMS) {
                _uiState.update { it.copy(selectionLimitReached = true) }
                return
            }
            selectedPhotos[photo.documentId] = photo
            selectedPhotoBytes += photo.sizeBytes ?: 0L
        } else {
            selectedPhotoBytes -= removed.sizeBytes ?: 0L
        }
        selectionGeneration++
        publishSelection(selectionLimitReached = false)
    }

    fun selectVisiblePhotos(photos: List<PhotoMetadata>) {
        val state = _uiState.value
        if (!state.canSelectForDeletion || photos.isEmpty()) return
        val current = currentPhotoIndex(state)
        if (photos.distinctBy(PhotoMetadata::documentId).size != photos.size ||
            photos.any { current[it.documentId] != it }
        ) return
        var limitReached = false
        photos.forEach { photo ->
            if (photo.documentId in selectedPhotos) return@forEach
            if (selectedPhotos.size >= MAX_PHOTO_SELECTION_ITEMS) {
                limitReached = true
                return@forEach
            }
            selectedPhotos[photo.documentId] = photo
            selectedPhotoBytes += photo.sizeBytes ?: 0L
        }
        selectionGeneration++
        publishSelection(selectionLimitReached = limitReached)
    }

    fun deselectVisiblePhotos(documentIds: Set<String>) {
        if (!_uiState.value.canSelectForDeletion || documentIds.isEmpty()) return
        var changed = false
        documentIds.forEach { documentId ->
            selectedPhotos.remove(documentId)?.let { removed ->
                selectedPhotoBytes -= removed.sizeBytes ?: 0L
                changed = true
            }
        }
        if (!changed) return
        selectionGeneration++
        publishSelection(selectionLimitReached = false)
    }

    fun clearPhotoSelection() {
        if (!_uiState.value.canSelectForDeletion) return
        if (selectedPhotos.isEmpty()) return
        clearSelectionInternal()
        publishSelection(selectionLimitReached = false)
    }

    fun openPhotoViewer(
        origin: PhotoViewerOrigin,
        orderedPhotos: List<PhotoMetadata>,
        openedPhoto: PhotoMetadata,
    ): Boolean {
        val state = _uiState.value
        if (state.isAnalyzing || state.allMutatingControlsLocked || orderedPhotos.isEmpty()) {
            return false
        }
        val current = currentPhotoIndex(state)
        if (orderedPhotos.any { current[it.documentId] != it } ||
            current[openedPhoto.documentId] != openedPhoto
        ) return false
        val session = PhotoViewerSession.create(
            origin = origin,
            orderedPhotos = orderedPhotos,
            openedDocumentId = openedPhoto.documentId,
        ) ?: return false
        _uiState.update { it.copy(viewerSession = session) }
        return true
    }

    fun updateViewerPage(page: Int) {
        val session = _uiState.value.viewerSession ?: return
        if (page !in session.photos.indices || page == session.currentPage) return
        _uiState.update { state ->
            if (state.viewerSession !== session) state else {
                state.copy(viewerSession = session.moveTo(page))
            }
        }
    }

    fun closePhotoViewer() {
        if (_uiState.value.allMutatingControlsLocked) return
        _uiState.update { it.copy(viewerSession = null) }
    }

    fun beginDeletion(): DeletionSelectionSnapshot? {
        val state = _uiState.value
        val selectedTreeUri = state.folderAccess?.tree?.value ?: return null
        if (state.analysisResultOrigin != AnalysisResultOrigin.CURRENTLY_SCANNED ||
            state.isAnalyzing ||
            state.allMutatingControlsLocked ||
            selectedPhotos.isEmpty() ||
            selectedPhotos.size > MAX_DELETE_REQUEST_ITEMS
        ) {
            return null
        }
        val selection = DeletionSelectionSnapshot(
            token = ++deletionTokenSequence,
            selectionGeneration = selectionGeneration,
            selectedTreeUri = selectedTreeUri,
            photos = selectedPhotos.values.map(PhotoMetadata::toDeletionSnapshot),
        )
        activeDeletion = ActiveDeletion(selection = selection)
        _uiState.update {
            it.copy(
                deletionPhase = DeletionPhase.PREPARING,
                deletionOutcome = null,
            )
        }
        return selection
    }

    fun acceptPreparedDeletion(prepared: PreparedPhotoDeletion): Boolean {
        val active = activeDeletion
        val isCurrent = active != null &&
            _uiState.value.deletionPhase == DeletionPhase.PREPARING &&
            active.selection == prepared.originalSelection &&
            prepared.verifiedTargets.size == prepared.selection.photos.size &&
            selectionGeneration == prepared.originalSelection.selectionGeneration
        if (!isCurrent) {
            if (activeMove?.copyResult != null) {
                finishMoveWithoutDeletion(DeletionOutcome.FAILED, clearSelection = false)
            } else {
                discardDeletionSession(DeletionOutcome.FAILED, clearSelection = false)
            }
            return false
        }
        activeDeletion = active.copy(prepared = prepared)
        _uiState.update {
            it.copy(
                deletionPhase = DeletionPhase.AWAITING_APP_CONFIRMATION,
                preparedDeletion = prepared,
                deletionResolutionSummary = prepared.resolutionSummary,
                movePhase = if (activeMove != null) {
                    MovePhase.AWAITING_APP_CONFIRMATION
                } else {
                    it.movePhase
                },
            )
        }
        return true
    }

    fun beginFinalDeletionValidation(prepared: PreparedPhotoDeletion): Boolean {
        val active = activeDeletion
        val isCurrent = active?.prepared === prepared &&
            _uiState.value.deletionPhase == DeletionPhase.AWAITING_APP_CONFIRMATION &&
            active.selection == prepared.originalSelection &&
            selectionGeneration == prepared.originalSelection.selectionGeneration
        if (!isCurrent) {
            if (activeMove?.copyResult != null) {
                finishMoveWithoutDeletion(DeletionOutcome.FAILED, clearSelection = false)
            } else {
                discardDeletionSession(DeletionOutcome.FAILED, clearSelection = false)
            }
            return false
        }
        _uiState.update {
            it.copy(
                deletionPhase = DeletionPhase.FINAL_VALIDATION,
                preparedDeletion = null,
                movePhase = if (activeMove != null) {
                    MovePhase.FINAL_VALIDATION
                } else {
                    it.movePhase
                },
            )
        }
        return true
    }

    /** Final token/generation check performed immediately before createDeleteRequest(). */
    fun authorizeOsDeleteRequest(
        finalized: FinalizedPhotoDeletion,
    ): DeletionRequestAuthorization? {
        val active = activeDeletion
        val prepared = active?.prepared
        val isCurrent = prepared != null &&
            _uiState.value.deletionPhase == DeletionPhase.FINAL_VALIDATION &&
            active.selection == prepared.originalSelection &&
            prepared.selection == finalized.selection &&
            finalized.verifiedTargets.size == finalized.selection.photos.size &&
            selectionGeneration == finalized.selection.selectionGeneration
        if (!isCurrent) {
            if (activeMove?.copyResult != null) {
                finishMoveWithoutDeletion(DeletionOutcome.FAILED, clearSelection = false)
            } else {
                discardDeletionSession(DeletionOutcome.FAILED, clearSelection = false)
            }
            return null
        }
        activeDeletion = active.copy(finalized = finalized)
        _uiState.update {
            it.copy(
                deletionPhase = DeletionPhase.AWAITING_OS_RESULT,
                movePhase = if (activeMove != null) {
                    MovePhase.AWAITING_OS_RESULT
                } else {
                    it.movePhase
                },
            )
        }
        return DeletionRequestAuthorization(
            token = finalized.selection.token,
            selectionGeneration = finalized.selection.selectionGeneration,
            mediaUris = finalized.mediaUris,
        )
    }

    fun cancelPreparedDeletion() {
        if (activeMove?.copyResult != null) {
            finishMoveWithoutDeletion(DeletionOutcome.CANCELLED, clearSelection = false)
        } else {
            discardDeletionSession(DeletionOutcome.CANCELLED, clearSelection = false)
        }
    }

    fun onDeletionStaleOrUnverifiable() {
        if (activeMove?.copyResult != null) {
            finishMoveWithoutDeletion(
                outcome = DeletionOutcome.STALE_REANALYSIS_REQUIRED,
                clearSelection = true,
            )
            _uiState.update { state ->
                state.copy(
                    analysisResultOrigin = state.snapshot?.let { AnalysisResultOrigin.CACHE_ONLY },
                )
            }
            return
        }
        discardDeletionSession(
            outcome = DeletionOutcome.STALE_REANALYSIS_REQUIRED,
            clearSelection = true,
        )
        _uiState.update { state ->
            state.copy(
                analysisResultOrigin = state.snapshot?.let { AnalysisResultOrigin.CACHE_ONLY },
            )
        }
    }

    fun onNoResolvableDeletionItems(summary: DeletionResolutionSummary) {
        if (activeMove?.copyResult != null) {
            finishMoveWithoutDeletion(
                outcome = DeletionOutcome.NO_SAFE_MEDIASTORE_ITEMS,
                clearSelection = false,
            )
        } else {
            discardDeletionSession(
                outcome = DeletionOutcome.NO_SAFE_MEDIASTORE_ITEMS,
                clearSelection = false,
            )
        }
        _uiState.update { it.copy(deletionResolutionSummary = summary) }
    }

    fun onDeleteRequestFailed() {
        if (activeMove?.copyResult != null) {
            finishMoveWithoutDeletion(DeletionOutcome.FAILED, clearSelection = false)
        } else {
            discardDeletionSession(DeletionOutcome.FAILED, clearSelection = false)
        }
    }

    fun onDeleteRequestResult(osConfirmed: Boolean) {
        val active = activeDeletion
        if (_uiState.value.deletionPhase != DeletionPhase.AWAITING_OS_RESULT ||
            active?.finalized == null
        ) {
            return
        }
        if (!osConfirmed) {
            if (activeMove?.copyResult != null) {
                finishMoveWithoutDeletion(DeletionOutcome.CANCELLED, clearSelection = false)
            } else {
                discardDeletionSession(DeletionOutcome.CANCELLED, clearSelection = false)
            }
            return
        }
        val completedMove = activeMove?.copyResult
        val deletedCandidateCount = active.finalized.selection.photos.size
        discardDeletionSession(DeletionOutcome.COMPLETED, clearSelection = true)
        if (completedMove != null) {
            activeMove = null
            _uiState.update {
                it.copy(
                    movePhase = MovePhase.IDLE,
                    pendingMovePlan = null,
                    moveResult = PhotoMoveResult(
                        copyResult = completedMove,
                        outcome = if (deletedCandidateCount == completedMove.succeeded) {
                            PhotoMoveOutcome.COMPLETED
                        } else {
                            PhotoMoveOutcome.PARTIALLY_COMPLETED
                        },
                        deletionCandidateCount = deletedCandidateCount,
                    ),
                    moveError = null,
                )
            }
        }
        update()
    }

    fun selectCopyDestination(access: CopyDestinationAccess) {
        val state = _uiState.value
        if (state.allMutatingControlsLocked || state.isAnalyzing) return
        val source = state.folderAccess
        val sourceDocumentId = source?.documentId ?: return
        val validationGeneration = ++copyDestinationValidationGeneration
        _uiState.update { it.copy(copyDestination = null, copyError = null, copyResult = null) }
        copyDestinationAccess = null
        viewModelScope.launch {
            val relation = try {
                copyTreeRelationValidator.validate(
                    sourceTreeUri = source.tree.value,
                    sourceTreeDocumentId = sourceDocumentId,
                    destination = access,
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                CopyTreeRelation.UNKNOWN
            }
            if (validationGeneration != copyDestinationValidationGeneration ||
                _uiState.value.folderAccess != source
            ) return@launch
            if (relation != CopyTreeRelation.DISJOINT) {
                runCatching { copyDestinationStore.clear() }
                _uiState.update {
                    it.copy(
                        copyError = if (relation == CopyTreeRelation.UNKNOWN) {
                            CopyError.DESTINATION_ACCESS_FAILED
                        } else {
                            CopyError.DESTINATION_OVERLAPS_SOURCE
                        }
                    )
                }
                return@launch
            }
            try {
                copyDestinationStore.persist(access)
                copyDestinationAccess = access
                _uiState.update {
                    it.copy(copyDestination = access, copyError = null, copyResult = null)
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(copyError = CopyError.DESTINATION_ACCESS_FAILED) }
            }
        }
    }

    fun requestMotionPhotoCopy() {
        val snapshot = currentCopyableSnapshot() ?: return
        val photos = snapshot.inspection.photos.filter { photo ->
            photo.motionPhotoStatus == MotionPhotoStatus.MOTION
        }
        prepareCopy(PhotoCopyCategory.MOTION_PHOTO, photos)
    }

    fun requestCompressionCandidateCopy(criteria: CompressionCopyCriteria) {
        if (criteria.minimumSizeBytes < 0L ||
            (!criteria.includeOtherDevice && !criteria.includeUnknownDevice)
        ) {
            _uiState.update { it.copy(copyError = CopyError.NO_ELIGIBLE_PHOTOS) }
            return
        }
        val snapshot = currentCopyableSnapshot() ?: return
        val photos = snapshot.inspection.photos.asSequence()
            .filter { (it.sizeBytes ?: -1L) >= criteria.minimumSizeBytes }
            .filter { photo ->
                (criteria.includeOtherDevice && photo.deviceOrigin == DeviceOrigin.OTHER_DEVICE) ||
                    (criteria.includeUnknownDevice && photo.deviceOrigin == DeviceOrigin.UNKNOWN)
            }
            .sortedByDescending { it.sizeBytes ?: -1L }
            .toList()
        prepareCopy(PhotoCopyCategory.COMPRESSION_CANDIDATE, photos)
    }

    fun requestSelectedMotionPhotoCopy(visibleDocumentIds: List<String>) {
        prepareSelectedCopy(
            category = PhotoCopyCategory.MOTION_PHOTO,
            visibleDocumentIds = visibleDocumentIds,
        ) { it.motionPhotoStatus == MotionPhotoStatus.MOTION }
    }

    fun requestSelectedCompressionCopy(visibleDocumentIds: List<String>) {
        prepareSelectedCopy(
            category = PhotoCopyCategory.COMPRESSION_CANDIDATE,
            visibleDocumentIds = visibleDocumentIds,
        ) { true }
    }

    fun requestSelectedPhotoCopy(visibleDocumentIds: List<String>) {
        prepareSelectedCopy(
            category = PhotoCopyCategory.SELECTED_PHOTOS,
            visibleDocumentIds = visibleDocumentIds,
        ) { true }
    }

    fun requestSelectedMotionPhotoMove(visibleDocumentIds: List<String>) {
        prepareSelectedMove(
            category = PhotoCopyCategory.MOTION_PHOTO,
            visibleDocumentIds = visibleDocumentIds,
        ) { it.motionPhotoStatus == MotionPhotoStatus.MOTION }
    }

    fun requestSelectedCompressionMove(visibleDocumentIds: List<String>) {
        prepareSelectedMove(
            category = PhotoCopyCategory.COMPRESSION_CANDIDATE,
            visibleDocumentIds = visibleDocumentIds,
        ) { true }
    }

    fun requestSelectedPhotoMove(visibleDocumentIds: List<String>) {
        prepareSelectedMove(
            category = PhotoCopyCategory.SELECTED_PHOTOS,
            visibleDocumentIds = visibleDocumentIds,
        ) { true }
    }

    fun confirmCopy() {
        val plan = activeCopyPlan ?: return
        val state = _uiState.value
        if (state.copyPhase != CopyPhase.AWAITING_CONFIRMATION ||
            state.pendingCopyPlan !== plan ||
            copyJob?.isActive == true
        ) {
            discardCopyPreparation()
            return
        }
        _uiState.update {
            it.copy(
                copyPhase = CopyPhase.COPYING,
                copyProgress = null,
                copyResult = null,
                copyError = null,
                copyCancellationRequested = false,
            )
        }
        copyJob = viewModelScope.launch {
            try {
                val result = photoCopyExecutor.execute(plan) { progress ->
                    if (activeCopyPlan === plan) {
                        _uiState.update { current -> current.copy(copyProgress = progress) }
                    }
                }
                finishCopy(plan, result)
            } catch (exception: PhotoCopyCancelledException) {
                finishCopy(plan, exception.partialResult)
            } catch (_: CancellationException) {
                finishCopy(plan, cancelledResult(plan))
            } catch (_: Exception) {
                if (activeCopyPlan === plan) {
                    activeCopyPlan = null
                    _uiState.update {
                        it.copy(
                            copyPhase = CopyPhase.IDLE,
                            pendingCopyPlan = null,
                            copyProgress = null,
                            copyError = CopyError.COPY_FAILED,
                            copyCancellationRequested = false,
                        )
                    }
                }
            } finally {
                copyJob = null
            }
        }
    }

    fun confirmMove() {
        val active = activeMove ?: return
        val plan = active.plan
        val state = _uiState.value
        if (state.movePhase != MovePhase.AWAITING_CONFIRMATION ||
            state.pendingMovePlan !== plan || copyJob?.isActive == true ||
            selectionGeneration != plan.selectionGeneration
        ) {
            discardMovePreparation()
            return
        }
        _uiState.update {
            it.copy(
                movePhase = MovePhase.COPYING,
                copyPhase = CopyPhase.COPYING,
                copyProgress = null,
                moveResult = null,
                moveError = null,
                copyCancellationRequested = false,
            )
        }
        copyJob = viewModelScope.launch {
            try {
                val currentPhotos = _uiState.value.snapshot?.inspection?.photos
                    ?.associateBy(PhotoMetadata::documentId)
                    ?: run {
                        failMoveBeforeDeletion(plan)
                        return@launch
                    }
                val eligible = plan.copyPlan.photos.all { snapshot ->
                    val photo = currentPhotos[snapshot.documentId] ?: return@all false
                    photoMoveEligibilityVerifier.isCurrentlyEligible(
                        photo,
                        plan.copyPlan.category,
                    )
                }
                if (!eligible) {
                    failMoveBeforeDeletion(plan)
                    return@launch
                }
                val result = photoCopyExecutor.execute(plan.copyPlan) { progress ->
                    if (activeMove?.plan === plan) {
                        _uiState.update { current -> current.copy(copyProgress = progress) }
                    }
                }
                finishMoveCopy(plan, result)
            } catch (exception: PhotoCopyCancelledException) {
                finishMoveCopy(plan, exception.partialResult)
            } catch (_: CancellationException) {
                finishMoveCopy(plan, cancelledResult(plan.copyPlan))
            } catch (_: Exception) {
                failMoveBeforeDeletion(plan)
            } finally {
                copyJob = null
            }
        }
    }

    fun cancelCopy() {
        when (_uiState.value.movePhase) {
            MovePhase.AWAITING_CONFIRMATION -> {
                discardMovePreparation()
                return
            }
            MovePhase.COPYING -> {
                _uiState.update { it.copy(copyCancellationRequested = true) }
                copyJob?.cancel()
                return
            }
            else -> Unit
        }
        when (_uiState.value.copyPhase) {
            CopyPhase.AWAITING_CONFIRMATION -> discardCopyPreparation()
            CopyPhase.COPYING -> {
                _uiState.update { it.copy(copyCancellationRequested = true) }
                copyJob?.cancel()
            }
            CopyPhase.IDLE -> Unit
        }
    }

    fun dismissCopyResult() {
        if (_uiState.value.copyPhase == CopyPhase.IDLE) {
            _uiState.update { it.copy(copyResult = null, copyError = null) }
        }
    }

    fun dismissMoveResult() {
        if (_uiState.value.movePhase == MovePhase.IDLE &&
            _uiState.value.deletionPhase == DeletionPhase.IDLE
        ) {
            _uiState.update { it.copy(moveResult = null, moveError = null) }
        }
    }

    private fun loadCached(access: FolderAccess) {
        val generation = ++requestGeneration
        analysisJob?.cancel()
        clearSelectionInternal()
        activeDeletion = null
        _uiState.value = GalleryUiState(
            isInitializing = true,
            folderAccess = access,
            copyDestination = copyDestinationAccess,
        )
        analysisJob = viewModelScope.launch {
            try {
                val cached = analysisEngine.loadCached(access.tree) { progress ->
                    publishProgress(generation, progress)
                }
                if (generation != requestGeneration) return@launch
                _uiState.value = GalleryUiState(
                    isInitializing = false,
                    folderAccess = access,
                    snapshot = cached,
                    analysisResultOrigin = cached?.let { AnalysisResultOrigin.CACHE_ONLY },
                    copyDestination = copyDestinationAccess,
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: SecurityException) {
                if (generation == requestGeneration) revokeSelection()
            } catch (_: Exception) {
                if (generation == requestGeneration) {
                    _uiState.value = GalleryUiState(
                        isInitializing = false,
                        folderAccess = access,
                        error = GalleryError.CACHE_FAILED,
                        copyDestination = copyDestinationAccess,
                    )
                }
            } finally {
                if (generation == requestGeneration) analysisJob = null
            }
        }
    }

    private fun startAnalysis(access: FolderAccess, selectionChanged: Boolean) {
        val generation = ++requestGeneration
        analysisJob?.cancel()
        clearSelectionInternal()
        activeDeletion = null
        val previousState = _uiState.value
        val previousSnapshot = if (selectionChanged) null else previousState.snapshot
        _uiState.value = GalleryUiState(
            isInitializing = false,
            folderAccess = access,
            snapshot = previousSnapshot,
            isAnalyzing = true,
            isUpdating = previousSnapshot != null,
            deletionOutcome = previousState.deletionOutcome,
            analysisResultOrigin = previousState.analysisResultOrigin,
            copyDestination = copyDestinationAccess,
            copyResult = previousState.copyResult,
            copyError = previousState.copyError,
        )
        analysisJob = viewModelScope.launch {
            try {
                if (selectionChanged) analysisEngine.clearCache()
                val snapshot = analysisEngine.analyze(
                    tree = access.tree,
                    currentDevice = currentDevice,
                ) { progress -> publishProgress(generation, progress) }
                if (generation != requestGeneration) return@launch
                val latestAccess = currentAccessOrNull()
                if (latestAccess?.tree != access.tree) {
                    revokeSelection()
                    return@launch
                }
                _uiState.value = GalleryUiState(
                    isInitializing = false,
                    folderAccess = latestAccess,
                    snapshot = snapshot,
                    deletionOutcome = previousState.deletionOutcome,
                    analysisResultOrigin = AnalysisResultOrigin.CURRENTLY_SCANNED,
                    copyDestination = copyDestinationAccess,
                    copyResult = previousState.copyResult,
                    copyError = previousState.copyError,
                )
            } catch (exception: CancellationException) {
                if (generation == requestGeneration) {
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            isUpdating = false,
                            progress = null,
                            wasCancelled = true,
                        )
                    }
                }
                throw exception
            } catch (_: SecurityException) {
                if (generation == requestGeneration) revokeSelection()
            } catch (_: Exception) {
                if (generation == requestGeneration) {
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            isUpdating = false,
                            progress = null,
                            error = GalleryError.SCAN_FAILED,
                        )
                    }
                }
            } finally {
                if (generation == requestGeneration) analysisJob = null
            }
        }
    }

    private fun publishProgress(generation: Long, progress: AnalysisProgress) {
        if (generation != requestGeneration) return
        _uiState.update { state ->
            state.copy(progress = progress)
        }
    }

    private fun currentAccessOrNull(): FolderAccess? = try {
        folderSelectionStore.current()
    } catch (_: Exception) {
        null
    }

    private fun restoreCopyDestination(source: FolderAccess) {
        val destination = try {
            copyDestinationStore.current()
        } catch (_: Exception) {
            null
        } ?: return
        selectCopyDestination(destination)
    }

    private fun clearCopyDestinationForSourceChange() {
        copyDestinationValidationGeneration++
        runCatching { copyDestinationStore.clear() }
        copyDestinationAccess = null
        _uiState.update { it.copy(copyDestination = null) }
    }

    private fun revokeSelection() {
        folderSelectionStore.clear()
        moveToUnselected(error = GalleryError.ACCESS_LOST)
    }

    private fun moveToUnselected(error: GalleryError?) {
        requestGeneration++
        analysisJob?.cancel()
        analysisJob = null
        clearSelectionInternal()
        activeDeletion = null
        _uiState.value = GalleryUiState(
            isInitializing = false,
            error = error,
            copyDestination = copyDestinationAccess,
        )
    }

    private fun publishSelection(selectionLimitReached: Boolean) {
        _uiState.update {
            it.copy(
                selectedPhotoIds = selectedPhotos.keys.toSet(),
                selectedPhotoBytes = selectedPhotoBytes,
                selectionLimitReached = selectionLimitReached,
                deletionOutcome = null,
            )
        }
    }

    private fun discardDeletionSession(
        outcome: DeletionOutcome?,
        clearSelection: Boolean,
    ) {
        activeDeletion = null
        if (clearSelection) clearSelectionInternal()
        _uiState.update {
            it.copy(
                selectedPhotoIds = selectedPhotos.keys.toSet(),
                selectedPhotoBytes = selectedPhotoBytes,
                selectionLimitReached = false,
                deletionOutcome = outcome,
                deletionPhase = DeletionPhase.IDLE,
                preparedDeletion = null,
            )
        }
    }

    private fun clearSelectionInternal() {
        selectedPhotos.clear()
        selectedPhotoBytes = 0L
        selectionGeneration++
    }

    private fun currentPhotoIndex(state: GalleryUiState): Map<String, PhotoMetadata> {
        val snapshot = state.snapshot
        if (snapshot == null) {
            indexedSnapshot = null
            indexedPhotos = emptyMap()
            return indexedPhotos
        }
        if (indexedSnapshot !== snapshot) {
            indexedSnapshot = snapshot
            indexedPhotos = snapshot.inspection.photos.associateBy(PhotoMetadata::documentId)
        }
        return indexedPhotos
    }

    private fun currentCopyableSnapshot() = _uiState.value.takeIf { state ->
        state.canPrepareCopy && state.copyPhase == CopyPhase.IDLE
    }?.snapshot

    private fun prepareCopy(
        category: PhotoCopyCategory,
        photos: List<PhotoMetadata>,
    ) {
        val state = _uiState.value
        val source = state.folderAccess
        val sourceDocumentId = source?.documentId
        val destination = state.copyDestination
        if (destination == null) {
            _uiState.update { it.copy(copyError = CopyError.DESTINATION_NOT_SELECTED) }
            return
        }
        if (source == null || sourceDocumentId.isNullOrBlank()) {
            _uiState.update { it.copy(copyError = CopyError.COPY_FAILED) }
            return
        }
        if (photos.isEmpty()) {
            _uiState.update { it.copy(copyError = CopyError.NO_ELIGIBLE_PHOTOS) }
            return
        }
        val currentPhotos = state.snapshot?.inspection?.photos
            ?.associateBy(PhotoMetadata::documentId)
            ?: return
        if (photos.distinctBy(PhotoMetadata::documentId).size != photos.size ||
            photos.any { currentPhotos[it.documentId] != it }
        ) {
            _uiState.update { it.copy(copyError = CopyError.COPY_FAILED) }
            return
        }
        val plan = newPhotoCopyPlan(
            token = ++copyTokenSequence,
            category = category,
            sourceTreeUri = source.tree.value,
            sourceTreeDocumentId = sourceDocumentId,
            destination = destination,
            photos = photos,
        )
        activeCopyPlan = plan
        _uiState.update {
            it.copy(
                copyPhase = CopyPhase.AWAITING_CONFIRMATION,
                pendingCopyPlan = plan,
                copyProgress = null,
                copyResult = null,
                copyError = null,
                copyCancellationRequested = false,
            )
        }
    }

    private fun prepareSelectedCopy(
        category: PhotoCopyCategory,
        visibleDocumentIds: List<String>,
        eligible: (PhotoMetadata) -> Boolean,
    ) {
        val state = _uiState.value
        if (visibleDocumentIds.isEmpty() ||
            visibleDocumentIds.distinct().size != visibleDocumentIds.size
        ) {
            _uiState.update { it.copy(copyError = CopyError.NO_ELIGIBLE_PHOTOS) }
            return
        }
        val current = currentPhotoIndex(state)
        if (visibleDocumentIds.any { it !in current }) {
            _uiState.update { it.copy(copyError = CopyError.COPY_FAILED) }
            return
        }
        val selectedSnapshot = selectedPhotos.toMap()
        val photos = visibleDocumentIds.mapNotNull { documentId ->
            val selected = selectedSnapshot[documentId] ?: return@mapNotNull null
            val currentPhoto = current[documentId]
            selected.takeIf { currentPhoto == selected && eligible(selected) }
        }
        prepareCopy(category, photos)
    }

    private fun prepareSelectedMove(
        category: PhotoCopyCategory,
        visibleDocumentIds: List<String>,
        eligible: (PhotoMetadata) -> Boolean,
    ) {
        val state = _uiState.value
        if (state.copyDestination == null) {
            _uiState.update { it.copy(moveError = MoveError.DESTINATION_NOT_SELECTED) }
            return
        }
        if (!state.canPrepareCopy || visibleDocumentIds.isEmpty() ||
            visibleDocumentIds.distinct().size != visibleDocumentIds.size
        ) {
            _uiState.update { it.copy(moveError = MoveError.NO_ELIGIBLE_PHOTOS) }
            return
        }
        val current = currentPhotoIndex(state)
        if (visibleDocumentIds.any { it !in current }) {
            _uiState.update { it.copy(moveError = MoveError.PREPARATION_FAILED) }
            return
        }
        val selectedSnapshot = selectedPhotos.toMap()
        val photos = visibleDocumentIds.mapNotNull { documentId ->
            val selected = selectedSnapshot[documentId] ?: return@mapNotNull null
            selected.takeIf { current[documentId] == selected && eligible(selected) }
        }
        prepareMove(category, photos)
    }

    private fun prepareMove(
        category: PhotoCopyCategory,
        photos: List<PhotoMetadata>,
    ) {
        val state = _uiState.value
        val source = state.folderAccess
        val sourceDocumentId = source?.documentId
        val destination = state.copyDestination
        when {
            destination == null -> {
                _uiState.update { it.copy(moveError = MoveError.DESTINATION_NOT_SELECTED) }
                return
            }
            photos.isEmpty() -> {
                _uiState.update { it.copy(moveError = MoveError.NO_ELIGIBLE_PHOTOS) }
                return
            }
            photos.size > MAX_DELETE_REQUEST_ITEMS -> {
                _uiState.update { it.copy(moveError = MoveError.TOO_MANY_PHOTOS) }
                return
            }
            source == null || sourceDocumentId.isNullOrBlank() -> {
                _uiState.update { it.copy(moveError = MoveError.PREPARATION_FAILED) }
                return
            }
        }
        val currentPhotos = state.snapshot?.inspection?.photos
            ?.associateBy(PhotoMetadata::documentId)
            ?: return
        if (photos.distinctBy(PhotoMetadata::documentId).size != photos.size ||
            photos.any { currentPhotos[it.documentId] != it }
        ) {
            _uiState.update { it.copy(moveError = MoveError.PREPARATION_FAILED) }
            return
        }
        val plan = newPhotoMovePlan(
            token = ++moveTokenSequence,
            selectionGeneration = selectionGeneration,
            copyToken = ++copyTokenSequence,
            category = category,
            sourceTreeUri = source.tree.value,
            sourceTreeDocumentId = requireNotNull(sourceDocumentId),
            destination = requireNotNull(destination),
            photos = photos,
        )
        activeMove = ActiveMove(plan)
        _uiState.update {
            it.copy(
                movePhase = MovePhase.AWAITING_CONFIRMATION,
                pendingMovePlan = plan,
                moveResult = null,
                moveError = null,
                copyProgress = null,
                copyCancellationRequested = false,
            )
        }
    }

    private suspend fun finishMoveCopy(plan: PhotoMovePlan, result: PhotoCopyResult) {
        if (activeMove?.plan !== plan) return
        _uiState.update {
            it.copy(
                copyPhase = CopyPhase.IDLE,
                copyProgress = null,
                copyCancellationRequested = false,
            )
        }
        if (result.cancelled || selectionGeneration != plan.selectionGeneration) {
            finishMoveAfterCopyOnly(
                plan = plan,
                result = result,
                outcome = if (result.succeeded > 0) {
                    PhotoMoveOutcome.COPIES_CREATED_ORIGINALS_RETAINED
                } else {
                    PhotoMoveOutcome.COPY_CANCELLED
                },
            )
            return
        }
        val selection = plan.deletionSelectionFor(
            copyResult = result,
            deletionToken = ++deletionTokenSequence,
            currentSelectionGeneration = selectionGeneration,
        )
        if (selection == null) {
            finishMoveAfterCopyOnly(
                plan = plan,
                result = result,
                outcome = if (result.succeeded > 0) {
                    PhotoMoveOutcome.COPIES_CREATED_ORIGINALS_RETAINED
                } else {
                    PhotoMoveOutcome.COPY_FAILED
                },
            )
            return
        }
        activeMove = ActiveMove(plan, result)
        activeDeletion = ActiveDeletion(selection)
        _uiState.update {
            it.copy(
                movePhase = MovePhase.PREPARING_DELETION,
                deletionPhase = DeletionPhase.PREPARING,
                pendingMovePlan = plan,
                preparedDeletion = null,
                deletionOutcome = null,
            )
        }
        val preparation = try {
            photoDeletionPreparer.prepare(selection)
        } catch (exception: CancellationException) {
            finishMoveWithoutDeletion(DeletionOutcome.CANCELLED, clearSelection = false)
            throw exception
        } catch (_: Exception) {
            finishMoveWithoutDeletion(DeletionOutcome.FAILED, clearSelection = false)
            return
        }
        when (preparation) {
            is com.morbee.galaxyphotoinspector.data.deletion.DeletionPreparationResult.Ready -> {
                acceptPreparedDeletion(preparation.prepared)
            }
            com.morbee.galaxyphotoinspector.data.deletion.DeletionPreparationResult
                .StaleOrUnverifiable -> onDeletionStaleOrUnverifiable()
            is com.morbee.galaxyphotoinspector.data.deletion.DeletionPreparationResult
                .NoResolvableItems -> onNoResolvableDeletionItems(preparation.summary)
        }
    }

    private fun failMoveBeforeDeletion(plan: PhotoMovePlan) {
        if (activeMove?.plan !== plan) return
        val result = cancelledResult(plan.copyPlan).copy(cancelled = false)
        finishMoveAfterCopyOnly(plan, result, PhotoMoveOutcome.COPY_FAILED)
    }

    private fun finishMoveAfterCopyOnly(
        plan: PhotoMovePlan,
        result: PhotoCopyResult,
        outcome: PhotoMoveOutcome,
    ) {
        if (activeMove?.plan !== plan) return
        activeMove = null
        activeDeletion = null
        _uiState.update {
            it.copy(
                movePhase = MovePhase.IDLE,
                pendingMovePlan = null,
                copyPhase = CopyPhase.IDLE,
                copyProgress = null,
                copyCancellationRequested = false,
                deletionPhase = DeletionPhase.IDLE,
                preparedDeletion = null,
                deletionResolutionSummary = null,
                moveResult = PhotoMoveResult(
                    copyResult = result,
                    outcome = outcome,
                    deletionCandidateCount = 0,
                ),
                moveError = null,
            )
        }
    }

    private fun finishMoveWithoutDeletion(
        outcome: DeletionOutcome,
        clearSelection: Boolean,
    ) {
        val move = activeMove ?: return
        val result = move.copyResult ?: return
        activeMove = null
        activeDeletion = null
        if (clearSelection) clearSelectionInternal()
        _uiState.update {
            it.copy(
                selectedPhotoIds = selectedPhotos.keys.toSet(),
                selectedPhotoBytes = selectedPhotoBytes,
                selectionLimitReached = false,
                deletionOutcome = outcome,
                deletionPhase = DeletionPhase.IDLE,
                preparedDeletion = null,
                movePhase = MovePhase.IDLE,
                pendingMovePlan = null,
                copyPhase = CopyPhase.IDLE,
                copyProgress = null,
                copyCancellationRequested = false,
                moveResult = PhotoMoveResult(
                    copyResult = result,
                    outcome = PhotoMoveOutcome.COPIES_CREATED_ORIGINALS_RETAINED,
                    deletionCandidateCount = 0,
                ),
                moveError = null,
            )
        }
    }

    private fun discardMovePreparation() {
        if (_uiState.value.movePhase == MovePhase.COPYING || activeMove?.copyResult != null) return
        activeMove = null
        _uiState.update {
            it.copy(
                movePhase = MovePhase.IDLE,
                pendingMovePlan = null,
                copyProgress = null,
                copyCancellationRequested = false,
            )
        }
    }

    private fun discardCopyPreparation() {
        if (_uiState.value.copyPhase == CopyPhase.COPYING) return
        activeCopyPlan = null
        _uiState.update {
            it.copy(
                copyPhase = CopyPhase.IDLE,
                pendingCopyPlan = null,
                copyProgress = null,
                copyCancellationRequested = false,
            )
        }
    }

    private fun finishCopy(plan: PhotoCopyPlan, result: PhotoCopyResult) {
        if (activeCopyPlan !== plan) return
        activeCopyPlan = null
        _uiState.update {
            it.copy(
                copyPhase = CopyPhase.IDLE,
                pendingCopyPlan = null,
                copyProgress = null,
                copyResult = result,
                copyError = null,
                copyCancellationRequested = false,
            )
        }
    }

    private fun cancelledResult(plan: PhotoCopyPlan) = PhotoCopyResult(
        category = plan.category,
        destinationName = plan.destination.displayName,
        total = plan.photos.size,
        succeeded = 0,
        failed = 0,
        skipped = 0,
        collisionRenamed = 0,
        cancelled = true,
        issues = emptyList(),
        omittedIssueCount = 0,
    )

    class Factory(
        private val analysisEngine: FolderAnalysisEngine,
        private val folderSelectionStore: FolderSelectionStore,
        private val copyDestinationStore: CopyDestinationStore,
        private val photoCopyExecutor: PhotoCopyExecutor,
        private val copyTreeRelationValidator: CopyTreeRelationValidator,
        private val photoDeletionPreparer: PhotoDeletionPreparer,
        private val currentDevice: DeviceIdentity,
        private val photoMoveEligibilityVerifier: PhotoMoveEligibilityVerifier =
            PhotoMoveEligibilityVerifier { _, _ -> true },
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(GalleryViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return GalleryViewModel(
                analysisEngine,
                folderSelectionStore,
                copyDestinationStore,
                photoCopyExecutor,
                copyTreeRelationValidator,
                photoDeletionPreparer,
                currentDevice,
                photoMoveEligibilityVerifier,
            ) as T
        }
    }
}

internal const val MAX_PHOTO_SELECTION_ITEMS = 10_000

private data class ActiveDeletion(
    val selection: DeletionSelectionSnapshot,
    val prepared: PreparedPhotoDeletion? = null,
    val finalized: FinalizedPhotoDeletion? = null,
)

private data class ActiveMove(
    val plan: PhotoMovePlan,
    val copyResult: PhotoCopyResult? = null,
)
