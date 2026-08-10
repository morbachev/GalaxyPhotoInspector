package com.morbee.galaxyphotoinspector.domain.selection

import com.morbee.galaxyphotoinspector.domain.model.TreeReference

interface FolderSelectionStore {
    fun current(): TreeReference?

    fun persist(tree: TreeReference)

    fun clear()
}

class LocalFolderRequiredException : IllegalArgumentException(
    "Only a local external-storage document tree can be selected."
)
