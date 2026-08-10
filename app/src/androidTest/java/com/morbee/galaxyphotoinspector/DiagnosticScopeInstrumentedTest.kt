package com.morbee.galaxyphotoinspector

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.morbee.galaxyphotoinspector.data.metadata.isDiagnosticDocumentInsideSelectedTree
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticScopeInstrumentedTest {
    private val tree = Uri.parse(
        "content://com.android.externalstorage.documents/tree/primary%3ADCIM"
    )

    @Test
    fun exactDocumentInsideSelectedTreeIsAccepted() {
        val document = Uri.parse(
            "content://com.android.externalstorage.documents/tree/primary%3ADCIM/" +
                "document/primary%3ADCIM%2FCamera%2Fsynthetic.jpg"
        )

        assertTrue(
            isDiagnosticDocumentInsideSelectedTree(
                tree,
                document,
                "primary:DCIM/Camera/synthetic.jpg",
            )
        )
    }

    @Test
    fun documentOutsideSelectedTreeIsRejected() {
        val document = Uri.parse(
            "content://com.android.externalstorage.documents/tree/primary%3ADCIM/" +
                "document/primary%3APictures%2Fsynthetic.jpg"
        )

        assertFalse(
            isDiagnosticDocumentInsideSelectedTree(
                tree,
                document,
                "primary:Pictures/synthetic.jpg",
            )
        )
    }
}
