package com.morbee.galaxyphotoinspector.domain.repository

import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.TreeReference

fun interface PhotoTreeRepository {
    suspend fun inspect(tree: TreeReference): FolderInspection
}
