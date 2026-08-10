package com.morbee.galaxyphotoinspector.domain.repository

import com.morbee.galaxyphotoinspector.domain.model.PhotoSummary

fun interface PhotoRepository {
    suspend fun getPhotos(): List<PhotoSummary>
}
