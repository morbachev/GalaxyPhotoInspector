package com.morbee.galaxyphotoinspector.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.morbee.galaxyphotoinspector.domain.model.PhotoAccess
import com.morbee.galaxyphotoinspector.domain.permission.PhotoAccessProvider
import com.morbee.galaxyphotoinspector.domain.repository.PhotoRepository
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
    private val photoRepository: PhotoRepository,
    private val photoAccessProvider: PhotoAccessProvider,
) : ViewModel() {

    private val _uiState = MutableStateFlow(GalleryUiState())
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var loadingAccess: PhotoAccess? = null
    private var requestGeneration = 0L

    fun refresh() {
        val access = photoAccessProvider.currentAccess()
        if (access == PhotoAccess.DENIED) {
            moveToDenied(error = null)
            return
        }

        if (loadJob?.isActive == true && loadingAccess == access) return

        startLoad(access)
    }

    fun onPhotoAccessFailure() {
        moveToDenied(error = GalleryError.PERMISSION_CHANGED)
    }

    private fun startLoad(access: PhotoAccess) {
        val generation = ++requestGeneration
        loadJob?.cancel()
        loadingAccess = access
        _uiState.update { currentState ->
            val accessChanged = currentState.access != access
            currentState.copy(
                isCheckingAccess = false,
                access = access,
                isLoading = true,
                hasLoaded = if (accessChanged) false else currentState.hasLoaded,
                photos = if (accessChanged) emptyList() else currentState.photos,
                error = null,
            )
        }

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val photos = photoRepository.getPhotos()
                currentCoroutineContext().ensureActive()
                if (generation != requestGeneration) return@launch

                val latestAccess = photoAccessProvider.currentAccess()
                if (latestAccess != access) {
                    loadJob = null
                    loadingAccess = null
                    if (latestAccess == PhotoAccess.DENIED) {
                        moveToDenied(error = GalleryError.PERMISSION_CHANGED)
                    } else {
                        startLoad(latestAccess)
                    }
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        access = access,
                        isLoading = false,
                        hasLoaded = true,
                        photos = photos,
                        error = null,
                    )
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: SecurityException) {
                if (generation == requestGeneration) {
                    moveToDenied(error = GalleryError.PERMISSION_CHANGED)
                }
            } catch (_: Exception) {
                if (generation == requestGeneration) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            hasLoaded = true,
                            error = GalleryError.LOAD_FAILED,
                        )
                    }
                }
            } finally {
                if (generation == requestGeneration && loadJob === currentCoroutineContext()[Job]) {
                    loadJob = null
                    loadingAccess = null
                }
            }
        }
        loadJob = job
        job.start()
    }

    private fun moveToDenied(error: GalleryError?) {
        requestGeneration++
        loadJob?.cancel()
        loadJob = null
        loadingAccess = null
        _uiState.value = GalleryUiState(
            isCheckingAccess = false,
            access = PhotoAccess.DENIED,
            error = error,
        )
    }

    class Factory(
        private val photoRepository: PhotoRepository,
        private val photoAccessProvider: PhotoAccessProvider,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(GalleryViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return GalleryViewModel(photoRepository, photoAccessProvider) as T
        }
    }
}
