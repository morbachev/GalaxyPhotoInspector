package com.morbee.galaxyphotoinspector.data.copy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.morbee.galaxyphotoinspector.data.saf.isSupportedLocalTreeUri
import com.morbee.galaxyphotoinspector.domain.model.TreeReference

/** Persists a separate read/write SAF grant used only as a copy destination. */
class SafCopyDestinationStore(context: Context) : CopyDestinationStore {
    private val resolver = context.contentResolver
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun current(): CopyDestinationAccess? {
        val value = preferences.getString(KEY_TREE_URI, null) ?: return null
        val uri = Uri.parse(value)
        val persistedPermission = resolver.persistedUriPermissions.firstOrNull { persisted ->
            persisted.uri == uri
        }
        val hasRequiredPermission = persistedPermission?.let { persisted ->
            persisted.isReadPermission && persisted.isWritePermission
        } == true
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        if (!isSupportedLocalTreeUri(uri) || !hasRequiredPermission || documentId.isNullOrBlank()) {
            clearStoredValue()
            if (persistedPermission != null) releaseGrant(uri)
            return null
        }
        return CopyDestinationAccess(
            tree = TreeReference(value),
            documentId = documentId,
            displayName = preferences.getString(KEY_DISPLAY_NAME, null),
        )
    }

    override fun persist(access: CopyDestinationAccess) {
        val uri = Uri.parse(access.tree.value)
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        require(isSupportedLocalTreeUri(uri) && documentId == access.documentId) {
            "Only an exact local external-storage destination tree is supported."
        }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        resolver.takePersistableUriPermission(uri, flags)
        val previousValue = preferences.getString(KEY_TREE_URI, null)
        val saved = preferences.edit()
            .putString(KEY_TREE_URI, uri.toString())
            .putString(KEY_DISPLAY_NAME, access.displayName)
            .commit()
        if (!saved) {
            if (previousValue != uri.toString()) releaseGrant(uri)
            error("The copy destination could not be saved locally.")
        }
        if (previousValue != null && previousValue != uri.toString()) {
            releaseGrant(Uri.parse(previousValue))
        }
    }

    override fun clear() {
        val previous = preferences.getString(KEY_TREE_URI, null)
        clearStoredValue()
        if (previous != null) releaseGrant(Uri.parse(previous))
    }

    private fun clearStoredValue() {
        preferences.edit().remove(KEY_TREE_URI).remove(KEY_DISPLAY_NAME).apply()
    }

    private fun releaseGrant(uri: Uri) {
        val permission = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return
        val flags = (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
            (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        if (flags == 0) return
        try {
            resolver.releasePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // The provider may already have revoked the destination grant.
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "copy_destination_folder"
        const val KEY_TREE_URI = "tree_uri"
        const val KEY_DISPLAY_NAME = "display_name"
    }
}
