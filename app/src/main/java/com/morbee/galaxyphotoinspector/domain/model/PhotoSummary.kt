package com.morbee.galaxyphotoinspector.domain.model

import android.net.Uri

data class PhotoSummary(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val width: Int?,
    val height: Int?,
    val dateTakenMillis: Long?,
    val relativePath: String?,
)
