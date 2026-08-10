package com.morbee.galaxyphotoinspector.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.morbee.galaxyphotoinspector.domain.duplicate.DuplicateCandidateAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.repository.PhotoTreeRepository
import com.morbee.galaxyphotoinspector.domain.selection.FolderSelectionStore
import com.morbee.galaxyphotoinspector.domain.selection.LocalFolderRequiredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class GalleryViewModel(
    private val photoTreeRepository: PhotoTreeRepository,
    private val folderSelectionStore: FolderSelectionStore,
    private val duplicateCandidateAnalyzer: DuplicateCandidateAnalyzer = DuplicateCandidateAnalyzer(),
) : ViewModel() {
    private val _uiState = MutableStateFlow(GalleryUiState())
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    private var inspectionJob: Job? = null
    private var inspectingTree: TreeReference? = null
    private var requestGeneration = 0L

    fun refresh() {
        val selection = try {
            folderSelectionStore.current()
        } catch (_: Exception) {
            null
        }

        if (selection == null) {
            moveToUnselected(
                error = if (_uiState.value.selectedTree != null) GalleryError.ACCESS_LOST else null
            )
            return
        }
        if (inspectionJob?.isActive == true && inspectingTree == selection) return
        startInspection(selection)
    }

    fun selectFolder(tree: TreeReference) {
        try {
            folderSelectionStore.persist(tree)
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
        startInspection(tree)
    }

    private fun startInspection(tree: TreeReference) {
        val generation = ++requestGeneration
        inspectionJob?.cancel()
        inspectingTree = tree
        _uiState.update { currentState ->
            val selectionChanged = currentState.selectedTree != tree
            currentState.copy(
                isCheckingSelection = false,
                selectedTree = tree,
                selectedFolderName = if (selectionChanged) null else currentState.selectedFolderName,
                isLoading = true,
                hasInspected = if (selectionChanged) false else currentState.hasInspected,
                photoCount = if (selectionChanged) 0 else currentState.photoCount,
                candidates = if (selectionChanged) {
                    DuplicateCandidates()
                } else {
                    currentState.candidates
                },
                error = null,
            )
        }

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val inspection = photoTreeRepository.inspect(tree)
                currentCoroutineContext().ensureActive()
                if (generation != requestGeneration) return@launch

                if (folderSelectionStore.current() != tree) {
                    moveToUnselected(error = GalleryError.ACCESS_LOST)
                    return@launch
                }

                val candidates = duplicateCandidateAnalyzer.analyze(inspection.photos)
                _uiState.update {
                    it.copy(
                        selectedFolderName = inspection.folderName,
                        isLoading = false,
                        hasInspected = true,
                        photoCount = inspection.photos.size,
                        candidates = candidates,
                        error = null,
                    )
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: SecurityException) {
                if (generation == requestGeneration) {
                    folderSelectionStore.clear()
                    moveToUnselected(error = GalleryError.ACCESS_LOST)
                }
            } catch (_: Exception) {
                if (generation == requestGeneration) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            hasInspected = false,
                            error = GalleryError.SCAN_FAILED,
                        )
                    }
                }
            } finally {
                if (generation == requestGeneration && inspectionJob === currentCoroutineContext()[Job]) {
                    inspectionJob = null
                    inspectingTree = null
                }
            }
        }
        inspectionJob = job
        job.start()
    }

    private fun moveToUnselected(error: GalleryError?) {
        requestGeneration++
        inspectionJob?.cancel()
        inspectionJob = null
        inspectingTree = null
        _uiState.value = GalleryUiState(
            isCheckingSelection = false,
            error = error,
        )
    }

    class Factory(
        private val photoTreeRepository: PhotoTreeRepository,
        private val folderSelectionStore: FolderSelectionStore,
        private val duplicateCandidateAnalyzer: DuplicateCandidateAnalyzer = DuplicateCandidateAnalyzer(),
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(GalleryViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return GalleryViewModel(
                photoTreeRepository,
                folderSelectionStore,
                duplicateCandidateAnalyzer,
            ) as T
        }
    }
}
