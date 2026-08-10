package com.morbee.galaxyphotoinspector.domain.permission

import com.morbee.galaxyphotoinspector.domain.model.PhotoAccess

fun interface PhotoAccessProvider {
    fun currentAccess(): PhotoAccess
}
