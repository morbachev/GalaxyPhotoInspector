package com.morbee.galaxyphotoinspector.domain.selection

import com.morbee.galaxyphotoinspector.domain.model.FolderAccess

interface FolderSelectionStore {
    fun current(): FolderAccess?

    fun persist(access: FolderAccess)

    fun clear()
}

class LocalFolderRequiredException : IllegalArgumentException(
    "Only a local external-storage document tree can be selected."
)
