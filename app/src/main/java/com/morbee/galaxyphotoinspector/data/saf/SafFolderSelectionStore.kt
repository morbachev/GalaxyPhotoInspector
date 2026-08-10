package com.morbee.galaxyphotoinspector.data.saf

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.selection.FolderSelectionStore
import com.morbee.galaxyphotoinspector.domain.selection.LocalFolderRequiredException

class SafFolderSelectionStore(
    context: Context,
) : FolderSelectionStore {
    private val contentResolver = context.contentResolver
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun current(): TreeReference? {
        val storedValue = preferences.getString(KEY_TREE_URI, null) ?: return null
        val uri = Uri.parse(storedValue)
        val stillGranted = isSupportedLocalTreeUri(uri) &&
            contentResolver.persistedUriPermissions.any { permission ->
                permission.uri == uri && permission.isReadPermission
            }
        if (!stillGranted) {
            preferences.edit().remove(KEY_TREE_URI).apply()
            return null
        }
        return TreeReference(storedValue)
    }

    override fun persist(tree: TreeReference) {
        val uri = Uri.parse(tree.value)
        if (!isSupportedLocalTreeUri(uri)) throw LocalFolderRequiredException()

        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val previousValue = preferences.getString(KEY_TREE_URI, null)
        val saved = preferences.edit().putString(KEY_TREE_URI, uri.toString()).commit()
        if (!saved) {
            if (previousValue != uri.toString()) releaseReadGrant(uri)
            error("The selected folder could not be saved locally.")
        }

        if (previousValue != null && previousValue != uri.toString()) {
            releaseReadGrant(Uri.parse(previousValue))
        }
    }

    override fun clear() {
        val previousValue = preferences.getString(KEY_TREE_URI, null)
        preferences.edit().remove(KEY_TREE_URI).apply()
        if (previousValue != null) releaseReadGrant(Uri.parse(previousValue))
    }

    private fun releaseReadGrant(uri: Uri) {
        try {
            contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // The system may already have revoked this read grant.
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "selected_photo_folder"
        const val KEY_TREE_URI = "tree_uri"
    }
}
