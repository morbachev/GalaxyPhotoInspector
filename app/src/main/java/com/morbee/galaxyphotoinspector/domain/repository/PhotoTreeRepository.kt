package com.morbee.galaxyphotoinspector.domain.repository

import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.TreeReference

data class DiscoveryProgress(
    val visitedEntries: Int,
    val discoveredPhotos: Int,
    val skipped: Int,
)

fun interface PhotoTreeRepository {
    suspend fun inspect(
        tree: TreeReference,
        onProgress: (DiscoveryProgress) -> Unit,
    ): FolderInspection
}
