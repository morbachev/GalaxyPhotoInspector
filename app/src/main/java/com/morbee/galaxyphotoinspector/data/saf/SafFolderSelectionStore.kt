package com.morbee.galaxyphotoinspector.data.saf

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.morbee.galaxyphotoinspector.domain.model.FolderAccess
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.selection.FolderSelectionStore
import com.morbee.galaxyphotoinspector.domain.selection.LocalFolderRequiredException

class SafFolderSelectionStore(
    context: Context,
) : FolderSelectionStore {
    private val contentResolver = context.contentResolver
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun current(): FolderAccess? {
        val storedValue = preferences.getString(KEY_TREE_URI, null) ?: return null
        val uri = Uri.parse(storedValue)
        val permission = contentResolver.persistedUriPermissions.firstOrNull { persisted ->
            persisted.uri == uri && persisted.isReadPermission
        }
        if (!isSupportedLocalTreeUri(uri) || permission == null) {
            preferences.edit().remove(KEY_TREE_URI).remove(KEY_DISPLAY_NAME).apply()
            return null
        }
        if (permission.isWritePermission) {
            try {
                contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                // The provider may already have revoked this legacy write grant.
            }
        }
        return FolderAccess(
            tree = TreeReference(storedValue),
            canWrite = false,
            displayName = preferences.getString(KEY_DISPLAY_NAME, null),
            documentId = runCatching { android.provider.DocumentsContract.getTreeDocumentId(uri) }
                .getOrNull(),
        )
    }

    override fun persist(access: FolderAccess) {
        require(!access.canWrite) { "The analysis source must remain read-only." }
        val uri = Uri.parse(access.tree.value)
        if (!isSupportedLocalTreeUri(uri)) throw LocalFolderRequiredException()

        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val previousValue = preferences.getString(KEY_TREE_URI, null)
        val saved = preferences.edit()
            .putString(KEY_TREE_URI, uri.toString())
            .putString(KEY_DISPLAY_NAME, access.displayName)
            .commit()
        if (!saved) {
            if (previousValue != uri.toString()) releaseGrant(uri)
            error("The selected folder could not be saved locally.")
        }

        if (previousValue != null && previousValue != uri.toString()) {
            releaseGrant(Uri.parse(previousValue))
        }
    }

    override fun clear() {
        val previousValue = preferences.getString(KEY_TREE_URI, null)
        preferences.edit().remove(KEY_TREE_URI).remove(KEY_DISPLAY_NAME).apply()
        if (previousValue != null) releaseGrant(Uri.parse(previousValue))
    }

    private fun releaseGrant(uri: Uri) {
        val permission = contentResolver.persistedUriPermissions.firstOrNull { it.uri == uri }
            ?: return
        val releaseFlags =
            (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        if (releaseFlags == 0) return
        try {
            contentResolver.releasePersistableUriPermission(uri, releaseFlags)
        } catch (_: SecurityException) {
            // The system may already have revoked this URI grant.
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "selected_photo_folder"
        const val KEY_TREE_URI = "tree_uri"
        const val KEY_DISPLAY_NAME = "display_name"
    }
}
