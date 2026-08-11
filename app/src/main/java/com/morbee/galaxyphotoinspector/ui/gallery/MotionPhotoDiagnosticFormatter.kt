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
    appendLine("ExifInterface readable: $exifInterfaceReadable")
    appendLine("Exif APP1 present: ${jpegStructure.exifApp1Present}")
    appendLine("Exif TIFF header present: ${jpegStructure.exifTiffHeaderPresent}")
    appendLine("Standard / Google Motion Photo detection")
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
    appendLine("JPEG marker summary:")
    appendLine("- is JPEG: ${jpegStructure.isJpeg}")
    appendLine("- scan complete: ${jpegStructure.scanComplete}")
    appendLine("- marker count: ${jpegStructure.segmentCount}")
    appendLine("- omitted marker records: ${jpegStructure.omittedSegmentCount}")
    appendLine("- EOI offset: ${jpegStructure.eoiOffset ?: "UNKNOWN"}")
    appendLine("- bytes after EOI: ${jpegStructure.bytesAfterEoi ?: "UNKNOWN"}")
    appendLine("- scan issue: ${jpegStructure.issue ?: "none"}")
    jpegStructure.segments.take(MAX_CLIPBOARD_SEGMENTS).forEach { segment ->
        append(
            "- ${segment.markerName} ${segment.markerCode}; offset=${segment.offset}; " +
                "total=${segment.totalLengthBytes}; payload=${segment.payloadLengthBytes ?: "none"}"
        )
        if (segment.classifications.isNotEmpty()) {
            append("; classifications=${segment.classifications.joinToString()}")
        }
        if (segment.markerName.startsWith("APP")) {
            segment.prefixHex?.take(MAX_CLIPBOARD_PREFIX_CHARS)?.let { append("; prefixHex=$it") }
        }
        appendLine()
    }
    if (jpegStructure.segments.size > MAX_CLIPBOARD_SEGMENTS) {
        appendLine("- marker output truncated at $MAX_CLIPBOARD_SEGMENTS records")
    }
    appendLine("Post-EOI data:")
    jpegStructure.postEoi?.let { postEoi ->
        appendLine("- length bytes: ${postEoi.lengthBytes}")
        appendLine("- scanned bytes: ${postEoi.scannedBytes}")
        appendLine("- scan truncated: ${postEoi.scanTruncated}")
        appendLine("- signatures: ${postEoi.signatures.ifEmpty { listOf("none") }.joinToString()}")
    } ?: appendLine("- none")
    appendLine("Provider metadata:")
    appendLine("- MediaStore URI available: ${providerMetadata.mediaStoreUriAvailable}")
    (providerMetadata.documentColumns + providerMetadata.mediaStoreColumns)
        .take(MAX_PROVIDER_COLUMNS_IN_CLIPBOARD)
        .forEach { column ->
            append("- ${column.columnName}: ${column.state.name}")
            column.safeSummary?.let { append("; ").append(it.take(MAX_PROVIDER_SUMMARY_CHARS)) }
            appendLine()
        }
    providerMetadata.providerXmpStatus?.let { status ->
        appendLine("- MediaStore XMP result: $status")
        appendLine("- MediaStore XMP reason: ${providerMetadata.providerXmpReason ?: "UNKNOWN"}")
        providerMetadata.providerXmpEvidence?.let { appendEvidence("MediaStore XMP evidence", it) }
    }
    appendLine("Possible related files inside selected tree:")
    appendLine("- scanned entries: ${relatedFiles.scannedEntries}")
    appendLine("- scan limit reached: ${relatedFiles.scanLimitReached}")
    appendLine("- unavailable reason: ${relatedFiles.unavailableReason ?: "none"}")
    relatedFiles.files.take(MAX_RELATED_FILES_IN_CLIPBOARD).forEach { related ->
        appendLine(
            "- mime=${related.mimeType}; size=${related.sizeBytes ?: "UNKNOWN"}; " +
                "relations=${related.relations.joinToString()}"
        )
    }
    appendLine("Samsung / Galaxy Motion investigation:")
    appendLine("- evidence level: ${samsungInvestigation.evidenceLevel.name}")
    appendLine("- result: ${samsungInvestigation.result.name}")
    appendLine("- reason: ${samsungInvestigation.reason.name}")
    appendLine(
        "- observations: " +
            samsungInvestigation.observations.ifEmpty { listOf("none") }.joinToString()
    )
    val sef = samsungInvestigation.sefTrailer
    appendLine("Samsung SEF / SEFT investigation:")
    appendLine("- trailer state: ${sef.state.name}")
    appendLine("- SEFT present: ${sef.seftPresent}")
    appendLine("- SEFH present: ${sef.sefhPresent}")
    appendLine("- footer offset: ${sef.footerOffset ?: "UNKNOWN"}")
    appendLine("- directory offset: ${sef.directoryOffset ?: "UNKNOWN"}")
    appendLine("- directory version: ${sef.directoryVersion ?: "UNKNOWN"}")
    appendLine("- entry count: ${sef.entryCount ?: "UNKNOWN"}")
    appendLine("Entries:")
    sef.entries.take(MAX_SAMSUNG_ENTRIES_IN_CLIPBOARD).forEach { entry ->
        appendLine(
            "- ${formatSamsungTag(entry.tagId)} ${entry.recognizedName ?: "UNKNOWN"}; " +
                "payload offset=${entry.payloadOffset}; payload length=${entry.payloadLength}"
        )
    }
    if (sef.entries.size > MAX_SAMSUNG_ENTRIES_IN_CLIPBOARD) {
        appendLine("- entry output truncated at $MAX_SAMSUNG_ENTRIES_IN_CLIPBOARD records")
    }
    appendLine("0x0BA1 PhotoEditor_Re_Edit_Data:")
    appendLine("- present: ${sef.photoEditor.present}")
    appendLine("- payload offset: ${sef.photoEditor.payloadOffset ?: "UNKNOWN"}")
    appendLine("- payload length: ${sef.photoEditor.payloadLength ?: "UNKNOWN"}")
    appendLine("- structured payload: ${sef.photoEditor.structuredPayload ?: "UNKNOWN"}")
    appendLine(
        "- motion-related keys: " +
            sef.photoEditor.motionRelatedKeys.ifEmpty { listOf("none") }.joinToString()
    )
    appendLine("0x0A30 MotionPhoto_Data:")
    appendLine("- present: ${sef.motionData.present}")
    appendLine("- payload offset: ${sef.motionData.payloadOffset ?: "UNKNOWN"}")
    appendLine("- payload length: ${sef.motionData.payloadLength ?: "UNKNOWN"}")
    appendLine("- safe prefix: ${sef.motionData.prefix ?: "none"}")
    appendLine("- format: ${sef.motionData.format.name}")
    appendLine("- video offset: ${sef.motionData.video.offset ?: "UNKNOWN"}")
    appendLine("- video length: ${sef.motionData.video.length ?: "UNKNOWN"}")
    appendLine("- video bounds valid: ${sef.motionData.video.boundsValid}")
    appendLine("- video signature: ${sef.motionData.video.signature ?: "none"}")
    appendLine("- ftyp/moov/mdat: ${sef.motionData.video.ftypPresent}/" +
        "${sef.motionData.video.moovPresent}/${sef.motionData.video.mdatPresent}")
    appendLine("- video track confirmed: ${sef.motionData.video.videoTrackConfirmed}")
    appendLine("- inspected box count: ${sef.motionData.video.inspectedBoxCount}")
    appendLine(
        "- known video sample entries: " +
            sef.motionData.video.knownVideoSampleEntries.ifEmpty { listOf("none") }.joinToString()
    )
    appendLine("- video issue: ${sef.motionData.video.issue ?: "none"}")
    appendLine("0x0A31 MotionPhoto_Version:")
    appendLine("- present: ${sef.motionVersion.present}")
    appendLine("- payload offset: ${sef.motionVersion.payloadOffset ?: "UNKNOWN"}")
    appendLine("- payload length: ${sef.motionVersion.payloadLength ?: "UNKNOWN"}")
    appendLine("- safe summary: ${sef.motionVersion.safeSummary ?: "none"}")
    appendLine("- parser issues: ${sef.issues.ifEmpty { listOf("none") }.joinToString()}")
    appendLine("- production classification: ${samsungInvestigation.result.name}")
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

private fun formatSamsungTag(tag: Int): String = "0x%04X".format(tag)

private const val MAX_CLIPBOARD_SEGMENTS = 128
private const val MAX_CLIPBOARD_PREFIX_CHARS = 48
private const val MAX_PROVIDER_COLUMNS_IN_CLIPBOARD = 32
private const val MAX_PROVIDER_SUMMARY_CHARS = 240
private const val MAX_RELATED_FILES_IN_CLIPBOARD = 24
private const val MAX_SAMSUNG_ENTRIES_IN_CLIPBOARD = 128
