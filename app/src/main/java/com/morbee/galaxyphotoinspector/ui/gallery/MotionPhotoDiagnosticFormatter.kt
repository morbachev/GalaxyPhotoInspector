package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoDiagnostic
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoEvidence

/** Produces a bounded metadata-only report. It never includes image bytes or raw XMP. */
internal fun MotionPhotoDiagnostic.toDiagnosticText(): String = buildString {
    appendLine("Galaxy Photo Inspector - Motion Photo diagnostic")
    appendLine("MIME: $mimeType")
    appendLine("File size bytes: ${fileSizeBytes ?: "UNKNOWN"}")
    appendLine("EXIF Make: ${exifMake ?: "UNKNOWN"}")
    appendLine("EXIF Model: ${exifModel ?: "UNKNOWN"}")
    appendLine("EXIF Software: ${exifSoftware ?: "UNKNOWN"}")
    appendLine("Current result: ${currentStatus.name}")
    appendLine("Current reason: ${currentReason.name}")
    appendEvidence("Current evidence", currentEvidence)
    appendLine("XMP sources:")
    if (xmpSources.isEmpty()) appendLine("- none")
    xmpSources.forEach { source ->
        appendLine(
            "- ${source.source}; ${source.sizeBytes} bytes; " +
                "used=${source.selectedForCurrentDetection}"
        )
    }
    alternateJpegApp1Status?.let { status ->
        appendLine("Alternate JPEG APP1 result: ${status.name}")
        appendLine("Alternate JPEG APP1 reason: ${alternateJpegApp1Reason?.name ?: "UNKNOWN"}")
        alternateJpegApp1Evidence?.let { appendEvidence("Alternate evidence", it) }
    }
    appendLine("Bounded tail scan bytes: $boundedTailScanBytes")
    appendLine("Tail ISOBMFF ftyp candidate offset: ${tailIsobmffOffset ?: "not found"}")
    appendLine("Notes:")
    if (notes.isEmpty()) appendLine("- none") else notes.forEach { appendLine("- $it") }
}

private fun StringBuilder.appendEvidence(label: String, evidence: MotionPhotoEvidence) {
    appendLine("$label:")
    appendLine("- XMP present: ${evidence.xmpPresent}")
    appendLine("- XMP size bytes: ${evidence.xmpSizeBytes ?: "UNKNOWN"}")
    appendLine("- Primary format: ${evidence.primaryFormat.name}")
    appendLine("- MotionPhoto: ${evidence.motionPhotoValue ?: "not found"}")
    appendLine("- MotionPhotoVersion: ${evidence.motionPhotoVersion ?: "not found"}")
    appendLine("- Namespaces: ${evidence.namespaces.ifEmpty { listOf("none") }.joinToString()}")
    appendLine(
        "- Relevant properties: " +
            evidence.relevantProperties
                .map(::propertyNameOnly)
                .distinct()
                .ifEmpty { listOf("none") }
                .joinToString()
    )
    appendLine(
        "- Legacy properties: " +
            evidence.legacyProperties.ifEmpty { listOf("none") }.joinToString()
    )
    appendLine("- Container items:")
    if (evidence.containerItems.isEmpty()) appendLine("  - none")
    evidence.containerItems.forEach { item ->
        appendLine(
            "  - semantic=${item.semantic}; mime=${item.mime}; " +
                "length=${item.lengthBytes ?: "none"}; padding=${item.paddingBytes ?: "none"}"
        )
    }
    appendLine("- Primary structure confirmed: ${evidence.primaryStructureConfirmed ?: "UNKNOWN"}")
    appendLine(
        "- MotionPhoto video data box confirmed: " +
            "${evidence.motionPhotoVideoDataBoxConfirmed ?: "UNKNOWN"}"
    )
    appendLine("- Video ISOBMFF confirmed: ${evidence.videoIsobmffConfirmed ?: "UNKNOWN"}")
    appendLine("- Video track confirmed: ${evidence.videoTrackConfirmed ?: "UNKNOWN"}")
    appendLine("- Estimated video start offset: ${evidence.estimatedVideoStartOffset ?: "UNKNOWN"}")
    appendLine("- Estimated video length bytes: ${evidence.estimatedVideoLengthBytes ?: "UNKNOWN"}")
}

private fun propertyNameOnly(property: String): String = property.substringBefore('=').take(240)
