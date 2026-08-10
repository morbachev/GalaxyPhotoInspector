package com.morbee.galaxyphotoinspector

import android.content.ClipDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.morbee.galaxyphotoinspector.ui.gallery.createSensitiveDiagnosticClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticClipboardInstrumentedTest {
    @Test
    fun diagnosticClipIsPlainTextAndMarkedSensitive() {
        val clip = createSensitiveDiagnosticClip("diagnostic", "technical evidence")

        assertEquals("technical evidence", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN))
        assertTrue(
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        )
    }
}
