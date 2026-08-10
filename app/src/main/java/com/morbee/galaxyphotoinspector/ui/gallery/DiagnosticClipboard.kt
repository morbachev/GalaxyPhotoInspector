package com.morbee.galaxyphotoinspector.ui.gallery

import android.content.ClipData
import android.content.ClipDescription
import android.os.PersistableBundle

/** Creates an explicitly user-requested diagnostic clip whose preview is privacy-protected. */
internal fun createSensitiveDiagnosticClip(label: String, text: String): ClipData =
    ClipData.newPlainText(label, text).also { clip ->
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
