package com.morbee.galaxyphotoinspector.data.metadata

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderMetadataSummarizerTest {
    @Test
    fun oemJsonSummaryKeepsTechnicalKeysButNeverValues() {
        val json = """
            {
              "motion_type": "private-person-value",
              "owner_name": "secret-owner",
              "cameraFormat": "private-format-value"
            }
        """.trimIndent().encodeToByteArray()

        val summary = summarizeProviderPayload(ProviderPayloadKind.OEM_JSON, json, json.size)

        assertTrue(summary.contains("motion_type"))
        assertTrue(summary.contains("cameraFormat"))
        assertFalse(summary.contains("private-person-value"))
        assertFalse(summary.contains("secret-owner"))
        assertFalse(summary.contains("private-format-value"))
        assertFalse(summary.contains("owner_name"))
    }

    @Test
    fun payloadSummaryReportsTruncationWithoutAppendingRawTail() {
        val bounded = "{\"motion\":\"safe-redacted\"}".encodeToByteArray()

        val summary = summarizeProviderPayload(
            ProviderPayloadKind.OEM_JSON,
            bounded,
            bounded.size + 1_000,
        )

        assertTrue(summary.contains("summaryTruncated=true"))
        assertFalse(summary.contains("safe-redacted"))
    }
}
