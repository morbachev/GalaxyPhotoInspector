package com.morbee.galaxyphotoinspector.data.copy

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract

/** Requests read/write capability only for a user-selected local destination tree. */
class OpenCopyDestinationTreeGrant : ActivityResultContract<Uri?, CopyDestinationAccess?>() {
    override fun createIntent(context: Context, input: Uri?): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            input?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
        }

    override fun parseResult(resultCode: Int, intent: Intent?): CopyDestinationAccess? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        val required = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (intent.flags and required != required) return null
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            ?.takeIf(String::isNotBlank)
            ?: return null
        return CopyDestinationAccess(
            tree = com.morbee.galaxyphotoinspector.domain.model.TreeReference(uri.toString()),
            documentId = documentId,
            displayName = documentId.substringAfterLast('/').substringAfterLast(':')
                .takeIf(String::isNotBlank),
        )
    }
}
