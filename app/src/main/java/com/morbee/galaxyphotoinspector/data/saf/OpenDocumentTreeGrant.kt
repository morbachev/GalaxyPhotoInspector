package com.morbee.galaxyphotoinspector.data.saf

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract
import com.morbee.galaxyphotoinspector.domain.model.FolderAccess
import com.morbee.galaxyphotoinspector.domain.model.TreeReference

class OpenDocumentTreeGrant : ActivityResultContract<Uri?, FolderAccess?>() {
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

    override fun parseResult(resultCode: Int, intent: Intent?): FolderAccess? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        if (intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null
        return FolderAccess(
            tree = TreeReference(uri.toString()),
            canWrite = intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0,
            displayName = runCatching {
                DocumentsContract.getTreeDocumentId(uri)
                    .substringAfterLast('/')
                    .substringAfterLast(':')
                    .takeIf(String::isNotBlank)
            }.getOrNull(),
        )
    }
}
