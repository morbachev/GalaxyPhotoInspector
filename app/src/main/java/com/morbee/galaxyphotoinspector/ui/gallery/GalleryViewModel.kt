package com.morbee.galaxyphotoinspector.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.morbee.galaxyphotoinspector.domain.model.PhotoAccess
import com.morbee.galaxyphotoinspector.domain.permission.PhotoAccessProvider
import com.morbee.galaxyphotoinspector.domain.repository.PhotoRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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

    fun refresh() {
        val access = photoAccessProvider.currentAccess()
        if (access == PhotoAccess.DENIED) {
            loadJob?.cancel()
            _uiState.value = GalleryUiState(
                isCheckingAccess = false,
                access = PhotoAccess.DENIED,
            )
            return
        }

        loadJob?.cancel()
        _uiState.update {
            it.copy(
                isCheckingAccess = false,
                access = access,
                isLoading = true,
                error = null,
            )
        }
        loadJob = viewModelScope.launch {
            try {
                val photos = photoRepository.getPhotos()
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
                _uiState.value = GalleryUiState(
                    isCheckingAccess = false,
                    access = PhotoAccess.DENIED,
                    error = GalleryError.PERMISSION_CHANGED,
                )
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        hasLoaded = true,
                        error = GalleryError.LOAD_FAILED,
                    )
                }
            }
        }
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
