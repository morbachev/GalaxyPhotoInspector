package com.morbee.galaxyphotoinspector.data.permission

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.morbee.galaxyphotoinspector.domain.model.PhotoAccess
import com.morbee.galaxyphotoinspector.domain.permission.PhotoAccessProvider

class AndroidPhotoAccessProvider(
    private val context: Context,
) : PhotoAccessProvider {

    override fun currentAccess(): PhotoAccess = when {
        isGranted(Manifest.permission.READ_MEDIA_IMAGES) -> PhotoAccess.FULL
        isGranted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> PhotoAccess.PARTIAL
        else -> PhotoAccess.DENIED
    }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        val requiredPermissions: Array<String>
            get() = arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
    }
}
