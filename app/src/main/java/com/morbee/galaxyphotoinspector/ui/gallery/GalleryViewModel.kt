package com.morbee.galaxyphotoinspector.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.morbee.galaxyphotoinspector.domain.analysis.FolderAnalysisEngine
import com.morbee.galaxyphotoinspector.domain.model.AnalysisProgress
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.FolderAccess
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.selection.FolderSelectionStore
import com.morbee.galaxyphotoinspector.domain.selection.LocalFolderRequiredException
import com.morbee.galaxyphotoinspector.data.deletion.MAX_DELETE_REQUEST_ITEMS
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
    private val currentDevice: DeviceIdentity,
) : ViewModel() {
    private val _uiState = MutableStateFlow(GalleryUiState())
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    private var initialized = false
    private var analysisJob: Job? = null
    private var requestGeneration = 0L
    private val selectedPhotos = LinkedHashMap<String, PhotoMetadata>()

    fun initialize() {
        if (initialized) return
        initialized = true
        val access = currentAccessOrNull()
        if (access == null) {
            moveToUnselected(error = null)
            return
        }
        loadCached(access)
    }

    fun selectFolder(access: FolderAccess) {
        try {
            folderSelectionStore.persist(access)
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
        startAnalysis(access, selectionChanged = true)
    }

    fun update() {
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
        if (_uiState.value.isAnalyzing) return
        if (selectedPhotos.remove(photo.documentId) == null) {
            if (selectedPhotos.size >= MAX_DELETE_REQUEST_ITEMS) {
                _uiState.update { it.copy(selectionLimitReached = true) }
                return
            }
            selectedPhotos[photo.documentId] = photo
        }
        publishSelection(selectionLimitReached = false)
    }

    fun clearPhotoSelection() {
        selectedPhotos.clear()
        publishSelection(selectionLimitReached = false)
    }

    fun selectedPhotosForDeletion(): List<PhotoMetadata> = selectedPhotos.values.toList()

    fun onDeleteRequestCompleted() {
        selectedPhotos.clear()
        _uiState.update {
            it.copy(
                selectedPhotoIds = emptySet(),
                selectionLimitReached = false,
                deletionOutcome = DeletionOutcome.COMPLETED,
            )
        }
        update()
    }

    fun onDeleteRequestCancelled() {
        _uiState.update { it.copy(deletionOutcome = DeletionOutcome.CANCELLED) }
    }

    fun onDeleteRequestFailed() {
        _uiState.update { it.copy(deletionOutcome = DeletionOutcome.FAILED) }
    }

    private fun loadCached(access: FolderAccess) {
        val generation = ++requestGeneration
        analysisJob?.cancel()
        selectedPhotos.clear()
        _uiState.value = GalleryUiState(
            isInitializing = true,
            folderAccess = access,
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
        selectedPhotos.clear()
        val previousState = _uiState.value
        val previousSnapshot = if (selectionChanged) null else previousState.snapshot
        _uiState.value = GalleryUiState(
            isInitializing = false,
            folderAccess = access,
            snapshot = previousSnapshot,
            isAnalyzing = true,
            isUpdating = previousSnapshot != null,
            deletionOutcome = previousState.deletionOutcome,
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

    private fun revokeSelection() {
        folderSelectionStore.clear()
        moveToUnselected(error = GalleryError.ACCESS_LOST)
    }

    private fun moveToUnselected(error: GalleryError?) {
        requestGeneration++
        analysisJob?.cancel()
        analysisJob = null
        selectedPhotos.clear()
        _uiState.value = GalleryUiState(
            isInitializing = false,
            error = error,
        )
    }

    private fun publishSelection(selectionLimitReached: Boolean) {
        _uiState.update {
            it.copy(
                selectedPhotoIds = selectedPhotos.keys.toSet(),
                selectionLimitReached = selectionLimitReached,
                deletionOutcome = null,
            )
        }
    }

    class Factory(
        private val analysisEngine: FolderAnalysisEngine,
        private val folderSelectionStore: FolderSelectionStore,
        private val currentDevice: DeviceIdentity,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(GalleryViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return GalleryViewModel(analysisEngine, folderSelectionStore, currentDevice) as T
        }
    }
}
