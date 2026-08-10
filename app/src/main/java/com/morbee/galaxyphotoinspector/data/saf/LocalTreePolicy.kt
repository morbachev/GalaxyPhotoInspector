package com.morbee.galaxyphotoinspector.data.saf

import android.net.Uri
import android.provider.DocumentsContract

internal const val LOCAL_EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

internal fun isSupportedLocalTreeUri(uri: Uri): Boolean =
    uri.scheme == "content" &&
        uri.authority == LOCAL_EXTERNAL_STORAGE_AUTHORITY &&
        DocumentsContract.isTreeUri(uri)
