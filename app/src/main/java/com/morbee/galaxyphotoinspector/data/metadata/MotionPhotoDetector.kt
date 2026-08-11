package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.MotionContainerItemInfo
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.MotionPrimaryFormat
import java.io.ByteArrayInputStream
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException

internal data class MotionPhotoResult(
    val status: MotionPhotoStatus,
    val reason: MotionPhotoReason,
    val evidence: MotionPhotoEvidence,
    val outcome: MotionDetectionOutcome,
    val estimatedStillBytes: Long? = null,
    val estimatedMotionBytes: Long? = null,
)

internal enum class MotionDetectionOutcome {
    POSITIVE,
    NEGATIVE,
    INDETERMINATE,
    NOT_APPLICABLE,
}

private data class MotionPhotoLayout(
    val primaryMime: String,
    val motionLengthBytes: Long,
)

private sealed interface XmpMotionMetadata {
    data object Absent : XmpMotionMetadata
    data object Disabled : XmpMotionMetadata
    data object NoMotionMetadata : XmpMotionMetadata
    data object LegacyOnly : XmpMotionMetadata
    data class Invalid(val reason: MotionPhotoReason) : XmpMotionMetadata
    data class Candidate(val layout: MotionPhotoLayout) : XmpMotionMetadata
}

private data class ParsedXmp(
    val metadata: XmpMotionMetadata,
    val evidence: MotionPhotoEvidence,
)

private object MotionPhotoXmpParser {
    fun parse(xmp: ByteArray?): ParsedXmp {
        if (xmp == null) {
            return ParsedXmp(XmpMotionMetadata.Absent, MotionPhotoEvidence())
        }
        val initialEvidence = MotionPhotoEvidence(
            xmpPresent = true,
            xmpSizeBytes = xmp.size,
            relevantProperties = rawPropertyHints(xmp),
        )
        if (xmp.isEmpty() || xmp.size > MAX_XMP_BYTES) {
            return ParsedXmp(
                XmpMotionMetadata.Invalid(MotionPhotoReason.XMP_INVALID_SIZE),
                initialEvidence,
            )
        }
        val xmlPacket = normalizeXmpPacket(xmp) ?: return ParsedXmp(
            XmpMotionMetadata.Invalid(MotionPhotoReason.XMP_PARSE_ERROR),
            initialEvidence,
        )
        if (containsForbiddenXmlDeclaration(xmlPacket)) {
            return ParsedXmp(
                XmpMotionMetadata.Invalid(MotionPhotoReason.XMP_PARSE_ERROR),
                initialEvidence,
            )
        }

        val document = try {
            secureDocumentBuilderFactory()
                .newDocumentBuilder()
                .apply {
                    setErrorHandler(ThrowingXmlErrorHandler)
                    setEntityResolver(RejectingEntityResolver)
                }
                .parse(ByteArrayInputStream(xmlPacket))
        } catch (_: Exception) {
            return ParsedXmp(
                XmpMotionMetadata.Invalid(MotionPhotoReason.XMP_PARSE_ERROR),
                initialEvidence,
            )
        }

        val motionValues = document.propertyValues(CAMERA_NAMESPACE, "MotionPhoto")
        val versionValues = document.propertyValues(CAMERA_NAMESPACE, "MotionPhotoVersion")
        val legacyProperties = LEGACY_PROPERTY_NAMES.filter { localName ->
            document.propertyValues(CAMERA_NAMESPACE, localName).isNotEmpty()
        }
        val evidence = initialEvidence.copy(
            namespaces = document.namespaceUris(),
            relevantProperties = document.relevantMotionProperties(),
            containerItems = document.containerItemEvidence(),
            motionPhotoValue = motionValues.singleOrNull(),
            motionPhotoVersion = versionValues.singleOrNull(),
            legacyProperties = legacyProperties,
        )

        if (motionValues.isEmpty()) {
            return when {
                legacyProperties.isNotEmpty() -> ParsedXmp(XmpMotionMetadata.LegacyOnly, evidence)
                document.elements(CONTAINER_NAMESPACE, "Directory").isNotEmpty() -> ParsedXmp(
                    XmpMotionMetadata.Invalid(MotionPhotoReason.CONTAINER_INVALID),
                    evidence,
                )
                else -> ParsedXmp(XmpMotionMetadata.NoMotionMetadata, evidence)
            }
        }
        if (motionValues.size != 1) {
            return ParsedXmp(
                XmpMotionMetadata.Invalid(MotionPhotoReason.MOTION_PROPERTY_INVALID),
                evidence,
            )
        }
        if (motionValues.single() != "1") {
            return ParsedXmp(XmpMotionMetadata.Disabled, evidence)
        }

        if (versionValues != listOf("1")) {
            return ParsedXmp(
                XmpMotionMetadata.Invalid(MotionPhotoReason.VERSION_MISSING_OR_UNSUPPORTED),
                evidence,
            )
        }

        val layout = parseLayout(document) ?: return ParsedXmp(
            XmpMotionMetadata.Invalid(MotionPhotoReason.CONTAINER_INVALID),
            evidence,
        )
        return ParsedXmp(XmpMotionMetadata.Candidate(layout), evidence)
    }

    private fun parseLayout(document: Document): MotionPhotoLayout? {
        val directories = document.elements(CONTAINER_NAMESPACE, "Directory")
        if (directories.size != 1) return null
        val sequence = directories.single().directChildElements()
            .singleOrNull { it.namespaceURI == RDF_NAMESPACE && it.localName == "Seq" }
            ?: return null
        val listItems = sequence.directChildElements()
        if (listItems.size !in 2..MAX_CONTAINER_ITEMS) return null
        if (listItems.any { it.namespaceURI != RDF_NAMESPACE || it.localName != "li" }) return null

        val items = listItems.map { listItem ->
            if (listItem.getAttributeNS(RDF_NAMESPACE, "parseType") != "Resource") return null
            val children = listItem.directChildElements()
            when {
                children.size == 1 && children.single().namespaceURI == CONTAINER_NAMESPACE &&
                    children.single().localName == "Item" -> children.single().toContainerItem()
                children.isEmpty() -> listItem.toContainerItem()
                else -> null
            } ?: return null
        }

        if (items.first().semantic != "Primary") return null
        if (items.count { it.semantic == "Primary" } != 1) return null
        if (items.last().semantic != "MotionPhoto") return null
        if (items.count { it.semantic == "MotionPhoto" } != 1) return null
        if (items.count { it.semantic == "GainMap" } > 1) return null
        if (items.any { it.semantic !in ALLOWED_SEMANTICS }) return null

        val primary = items.first()
        if (primary.mime !in IMAGE_MIME_TYPES) return null
        if (primary.length != null && primary.length != 0L) return null
        if (items.drop(1).any { it.length == null || it.padding != null }) return null
        if (items.drop(1).any { requireNotNull(it.length) < 0L }) return null
        if (items.drop(1).any { it.mime !in ALL_ITEM_MIME_TYPES }) return null

        val motion = items.last()
        val motionLength = motion.length?.takeIf { it > 0L } ?: return null
        if (motion.mime !in VIDEO_MIME_TYPES) return null
        if (!secondaryLengthsFitInLong(items.drop(1))) return null

        when (primary.mime) {
            "image/jpeg" -> if (primary.padding != null && primary.padding <= 0L) return null
            "image/heic", "image/avif" ->
                if (primary.padding != MPVD_HEADER_BYTES.toLong()) return null
            else -> return null
        }
        return MotionPhotoLayout(
            primaryMime = primary.mime,
            motionLengthBytes = motionLength,
        )
    }

    private fun Element.toContainerItem(): ContainerItem? {
        fun requiredAttribute(localName: String): String? =
            takeIf { hasAttributeNS(ITEM_NAMESPACE, localName) }
                ?.getAttributeNS(ITEM_NAMESPACE, localName)
                ?.trim()
                ?.takeIf(String::isNotEmpty)

        fun optionalLong(localName: String): Long? {
            if (!hasAttributeNS(ITEM_NAMESPACE, localName)) return null
            return getAttributeNS(ITEM_NAMESPACE, localName).trim().toLongOrNull()
        }

        val mime = requiredAttribute("Mime") ?: return null
        val semantic = requiredAttribute("Semantic") ?: return null
        val length = optionalLong("Length")
        if (hasAttributeNS(ITEM_NAMESPACE, "Length") && length == null) return null
        val padding = optionalLong("Padding")
        if (hasAttributeNS(ITEM_NAMESPACE, "Padding") && padding == null) return null
        return ContainerItem(mime, semantic, length, padding)
    }

    private fun secondaryLengthsFitInLong(items: List<ContainerItem>): Boolean {
        var total = 0L
        for (item in items) {
            val length = item.length ?: return false
            if (Long.MAX_VALUE - total < length) return false
            total += length
        }
        return true
    }
}

/** Google/Android Motion Photo Format 1 detector; Samsung investigation is intentionally separate. */
internal object MotionPhotoDetector {
    fun detect(
        xmp: ByteArray?,
        fileMimeType: String,
        fileSizeBytes: Long?,
        checkpoint: () -> Unit = {},
        readAt: (offset: Long, byteCount: Int) -> ByteArray?,
    ): MotionPhotoResult {
        checkpoint()
        val parsed = MotionPhotoXmpParser.parse(xmp)
        var evidence = parsed.evidence.copy(primaryFormat = fileMimeType.toPrimaryFormat())
        when (val metadata = parsed.metadata) {
            XmpMotionMetadata.Absent -> return result(
                MotionPhotoStatus.NOT_MOTION,
                MotionPhotoReason.XMP_NOT_FOUND,
                evidence,
                MotionDetectionOutcome.NEGATIVE,
            )
            XmpMotionMetadata.Disabled -> return result(
                MotionPhotoStatus.NOT_MOTION,
                MotionPhotoReason.MOTION_DISABLED,
                evidence,
                MotionDetectionOutcome.NEGATIVE,
            )
            XmpMotionMetadata.NoMotionMetadata -> return result(
                MotionPhotoStatus.NOT_MOTION,
                MotionPhotoReason.MOTION_METADATA_NOT_PRESENT,
                evidence,
                MotionDetectionOutcome.NEGATIVE,
            )
            XmpMotionMetadata.LegacyOnly -> return result(
                MotionPhotoStatus.UNKNOWN,
                MotionPhotoReason.LEGACY_METADATA_ONLY,
                evidence,
                MotionDetectionOutcome.INDETERMINATE,
            )
            is XmpMotionMetadata.Invalid -> return result(
                MotionPhotoStatus.UNKNOWN,
                metadata.reason,
                evidence,
                MotionDetectionOutcome.INDETERMINATE,
            )
            is XmpMotionMetadata.Candidate -> Unit
        }

        val layout = parsed.metadata.layout
        if (fileMimeType != layout.primaryMime) {
            return result(
                MotionPhotoStatus.UNKNOWN,
                MotionPhotoReason.MIME_MISMATCH,
                evidence,
                MotionDetectionOutcome.INDETERMINATE,
            )
        }
        val fileSize = fileSizeBytes?.takeIf { it > 0L }
            ?: return result(
                MotionPhotoStatus.UNKNOWN,
                MotionPhotoReason.FILE_SIZE_UNAVAILABLE,
                evidence,
                MotionDetectionOutcome.INDETERMINATE,
            )
        val motionBytes = layout.motionLengthBytes
        if (motionBytes < MIN_VIDEO_BYTES || motionBytes >= fileSize) {
            return result(
                MotionPhotoStatus.UNKNOWN,
                MotionPhotoReason.VIDEO_LENGTH_INVALID,
                evidence.copy(estimatedVideoLengthBytes = motionBytes),
                MotionDetectionOutcome.INDETERMINATE,
            )
        }
        val videoStart = fileSize - motionBytes
        evidence = evidence.copy(
            estimatedVideoStartOffset = videoStart,
            estimatedVideoLengthBytes = motionBytes,
        )

        val jpegConfirmed: Boolean?
        val mpvdConfirmed: Boolean?
        val primaryConfirmed = when (layout.primaryMime) {
            "image/jpeg" -> {
                jpegConfirmed = hasJpegStart(readAt)
                mpvdConfirmed = null
                jpegConfirmed
            }
            "image/heic", "image/avif" -> {
                jpegConfirmed = null
                mpvdConfirmed = hasMotionPhotoVideoDataBox(videoStart, motionBytes, readAt)
                hasIsoBmffFileTypeAt(0L, fileSize, readAt) && mpvdConfirmed
            }
            else -> {
                jpegConfirmed = null
                mpvdConfirmed = null
                false
            }
        }
        evidence = evidence.copy(
            primaryStructureConfirmed = primaryConfirmed,
            motionPhotoVideoDataBoxConfirmed = mpvdConfirmed,
        )
        if (!primaryConfirmed) {
            return result(
                MotionPhotoStatus.UNKNOWN,
                MotionPhotoReason.PRIMARY_STRUCTURE_UNCONFIRMED,
                evidence,
                MotionDetectionOutcome.INDETERMINATE,
            )
        }

        val videoVerification = BoundedIsobmffVideoVerifier.verify(
            reader = DiagnosticRandomAccessReader(readAt),
            offset = videoStart,
            length = motionBytes,
            checkpoint = checkpoint,
        )
        evidence = evidence.copy(
            videoIsobmffConfirmed = videoVerification.ftypPresent &&
                videoVerification.moovPresent && videoVerification.mdatPresent,
            videoTrackConfirmed = videoVerification.videoTrackConfirmed,
        )
        if (!videoVerification.ftypPresent) {
            return result(
                MotionPhotoStatus.UNKNOWN,
                MotionPhotoReason.VIDEO_ISOBMFF_UNCONFIRMED,
                evidence,
                MotionDetectionOutcome.INDETERMINATE,
            )
        }
        if (!videoVerification.structureValid || !videoVerification.videoTrackConfirmed) {
            return result(
                status = MotionPhotoStatus.UNKNOWN,
                reason = MotionPhotoReason.VIDEO_TRACK_UNCONFIRMED,
                evidence = evidence,
                outcome = MotionDetectionOutcome.INDETERMINATE,
            )
        }
        return MotionPhotoResult(
            status = MotionPhotoStatus.MOTION,
            reason = MotionPhotoReason.CONFIRMED_FORMAT_1,
            evidence = evidence,
            outcome = MotionDetectionOutcome.POSITIVE,
            estimatedStillBytes = videoStart,
            estimatedMotionBytes = motionBytes,
        )
    }

    private fun result(
        status: MotionPhotoStatus,
        reason: MotionPhotoReason,
        evidence: MotionPhotoEvidence,
        outcome: MotionDetectionOutcome,
    ) = MotionPhotoResult(status, reason, evidence, outcome)

    private fun hasJpegStart(readAt: (Long, Int) -> ByteArray?): Boolean {
        val bytes = readAt(0L, JPEG_SIGNATURE_BYTES) ?: return false
        return bytes.size >= JPEG_SIGNATURE_BYTES &&
            bytes[0] == 0xff.toByte() &&
            bytes[1] == 0xd8.toByte() &&
            bytes[2] == 0xff.toByte()
    }

    private fun hasMotionPhotoVideoDataBox(
        videoStart: Long,
        motionBytes: Long,
        readAt: (Long, Int) -> ByteArray?,
    ): Boolean {
        if (videoStart < MPVD_HEADER_BYTES || motionBytes > UINT32_MAX - MPVD_HEADER_BYTES) {
            return false
        }
        val header = readAt(videoStart - MPVD_HEADER_BYTES, MPVD_HEADER_BYTES) ?: return false
        if (header.size < MPVD_HEADER_BYTES) return false
        return header.readUInt32(0) == motionBytes + MPVD_HEADER_BYTES &&
            header.boxType(4) == MPVD_BOX_TYPE
    }

    private fun hasIsoBmffFileTypeAt(
        offset: Long,
        availableBytes: Long,
        readAt: (Long, Int) -> ByteArray?,
    ): Boolean {
        val bytes = readAt(offset, ISOBMFF_PROBE_BYTES) ?: return false
        if (bytes.size < STANDARD_BOX_HEADER_BYTES + FTYP_PAYLOAD_MIN_BYTES) return false
        val shortSize = bytes.readUInt32(0)
        val headerBytes: Int
        val boxSize: Long
        when (shortSize) {
            0L -> return false
            1L -> {
                if (bytes.size < LARGE_BOX_HEADER_BYTES + FTYP_PAYLOAD_MIN_BYTES) return false
                boxSize = bytes.readUInt64(8) ?: return false
                headerBytes = LARGE_BOX_HEADER_BYTES
            }
            else -> {
                boxSize = shortSize
                headerBytes = STANDARD_BOX_HEADER_BYTES
            }
        }
        if (bytes.boxType(4) != FTYP_BOX_TYPE) return false
        if (boxSize < headerBytes + FTYP_PAYLOAD_MIN_BYTES || boxSize > availableBytes) return false
        return (headerBytes until headerBytes + 4).all { index ->
            bytes[index].toInt() and 0xff in PRINTABLE_ASCII
        }
    }
}

private data class ContainerItem(
    val mime: String,
    val semantic: String,
    val length: Long?,
    val padding: Long?,
)

private fun Document.propertyValues(namespace: String, localName: String): List<String> = buildList {
    elements(namespace, localName).forEach { element ->
        element.textContent.trim().takeIf(String::isNotEmpty)?.let(::add)
    }
    val allElements = getElementsByTagName("*")
    for (index in 0 until allElements.length) {
        val element = allElements.item(index) as Element
        if (element.hasAttributeNS(namespace, localName)) {
            element.getAttributeNS(namespace, localName)
                .trim()
                .takeIf(String::isNotEmpty)
                ?.let(::add)
        }
    }
}

private fun Document.namespaceUris(): List<String> {
    val namespaces = linkedSetOf<String>()
    val allElements = getElementsByTagName("*")
    for (index in 0 until allElements.length) {
        val element = allElements.item(index) as Element
        element.namespaceURI?.takeIf(String::isNotBlank)?.let(namespaces::add)
        val attributes = element.attributes
        for (attributeIndex in 0 until attributes.length) {
            val attribute = attributes.item(attributeIndex)
            if (attribute.nodeName == "xmlns" || attribute.prefix == "xmlns") {
                attribute.nodeValue?.takeIf(String::isNotBlank)?.let(namespaces::add)
            }
        }
        if (namespaces.size >= MAX_DIAGNOSTIC_ENTRIES) break
    }
    return namespaces.take(MAX_DIAGNOSTIC_ENTRIES)
}

private fun Document.relevantMotionProperties(): List<String> {
    val properties = linkedSetOf<String>()
    val allElements = getElementsByTagName("*")
    for (index in 0 until allElements.length) {
        val element = allElements.item(index) as Element
        if (element.localName.isMotionRelevantName()) {
            properties += element.asDiagnosticProperty(element.textContent)
        }
        val attributes = element.attributes
        for (attributeIndex in 0 until attributes.length) {
            val attribute = attributes.item(attributeIndex)
            if (attribute.localName.isMotionRelevantName()) {
                properties += "${attribute.namespaceURI.orEmpty()}#${attribute.localName}=" +
                    attribute.nodeValue.orEmpty().limited()
            }
        }
        if (properties.size >= MAX_DIAGNOSTIC_ENTRIES) break
    }
    return properties.take(MAX_DIAGNOSTIC_ENTRIES)
}

private fun Document.containerItemEvidence(): List<MotionContainerItemInfo> {
    val nestedItems = elements(CONTAINER_NAMESPACE, "Item")
    val directItems = elements(RDF_NAMESPACE, "li").filter { element ->
        element.hasAttributeNS(ITEM_NAMESPACE, "Mime") ||
            element.hasAttributeNS(ITEM_NAMESPACE, "Semantic")
    }
    return (nestedItems + directItems).take(MAX_CONTAINER_ITEMS).map { element ->
            MotionContainerItemInfo(
                mime = element.getAttributeNS(ITEM_NAMESPACE, "Mime").limited(),
                semantic = element.getAttributeNS(ITEM_NAMESPACE, "Semantic").limited(),
                lengthBytes = element.getAttributeNS(ITEM_NAMESPACE, "Length").toLongOrNull(),
                paddingBytes = element.getAttributeNS(ITEM_NAMESPACE, "Padding").toLongOrNull(),
            )
        }
}

private fun Element.asDiagnosticProperty(value: String): String =
    "${namespaceURI.orEmpty()}#$localName=${value.trim().limited()}"

private fun String?.isMotionRelevantName(): Boolean {
    val name = this ?: return false
    return name.contains("motion", ignoreCase = true) ||
        name.contains("microvideo", ignoreCase = true) ||
        name in setOf("Directory", "Item", "Mime", "Semantic", "Length", "Padding")
}

private fun rawPropertyHints(xmp: ByteArray): List<String> {
    val raw = xmp.toString(Charsets.UTF_8)
    return (KNOWN_NAMESPACE_URIS + KNOWN_PROPERTY_NAMES)
        .filter(raw::contains)
        .take(MAX_DIAGNOSTIC_ENTRIES)
}

private fun String.limited(): String = take(MAX_DIAGNOSTIC_VALUE_CHARS)

private fun Document.elements(namespace: String, localName: String): List<Element> {
    val nodes = getElementsByTagNameNS(namespace, localName)
    return List(nodes.length) { index -> nodes.item(index) as Element }
}

private fun Element.directChildElements(): List<Element> = buildList {
    val children = childNodes
    for (index in 0 until children.length) {
        val child = children.item(index)
        if (child.nodeType == Node.ELEMENT_NODE) add(child as Element)
    }
}

private fun secureDocumentBuilderFactory(): DocumentBuilderFactory =
    DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isValidating = false
        isExpandEntityReferences = false
        isXIncludeAware = false
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        setAttribute(ACCESS_EXTERNAL_DTD, "")
        setAttribute(ACCESS_EXTERNAL_SCHEMA, "")
    }

private fun containsForbiddenXmlDeclaration(bytes: ByteArray): Boolean {
    val ascii = bytes.toString(Charsets.UTF_8).uppercase(Locale.ROOT)
    return "<!DOCTYPE" in ascii || "<!ENTITY" in ascii
}

/** Accepts the two public API forms: a pure XMP packet or an APP1 standard-XMP payload. */
private fun normalizeXmpPacket(bytes: ByteArray): ByteArray? {
    var start = if (bytes.startsWith(STANDARD_XMP_APP1_IDENTIFIER)) {
        STANDARD_XMP_APP1_IDENTIFIER.size
    } else {
        0
    }
    var end = bytes.size
    while (start < end && bytes[start].isXmlEdgePadding()) start++
    while (end > start && bytes[end - 1].isXmlEdgePadding()) end--
    if (start >= end) return null
    return bytes.copyOfRange(start, end)
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { index -> this[index] == prefix[index] }

private fun Byte.isXmlEdgePadding(): Boolean = when (toInt() and 0xff) {
    0, 0x09, 0x0a, 0x0d, 0x20 -> true
    else -> false
}

private object ThrowingXmlErrorHandler : ErrorHandler {
    override fun warning(exception: SAXParseException) = Unit
    override fun error(exception: SAXParseException) = throw exception
    override fun fatalError(exception: SAXParseException) = throw exception
}

private object RejectingEntityResolver : EntityResolver {
    override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
        throw SAXException("External XML entities are forbidden.")
}

private val STANDARD_XMP_APP1_IDENTIFIER =
    "http://ns.adobe.com/xap/1.0/\u0000".encodeToByteArray()

private fun ByteArray.readUInt32(offset: Int): Long {
    if (offset < 0 || size - offset < 4) return -1L
    return ((this[offset].toLong() and 0xffL) shl 24) or
        ((this[offset + 1].toLong() and 0xffL) shl 16) or
        ((this[offset + 2].toLong() and 0xffL) shl 8) or
        (this[offset + 3].toLong() and 0xffL)
}

private fun ByteArray.readUInt64(offset: Int): Long? {
    if (offset < 0 || size - offset < 8 || (this[offset].toInt() and 0x80) != 0) return null
    var value = 0L
    repeat(8) { index -> value = (value shl 8) or (this[offset + index].toLong() and 0xff) }
    return value
}

private fun ByteArray.boxType(offset: Int): String? {
    if (offset < 0 || size - offset < 4) return null
    return String(this, offset, 4, Charsets.US_ASCII)
}

private fun String.toPrimaryFormat(): MotionPrimaryFormat = when (lowercase(Locale.ROOT)) {
    "image/jpeg" -> MotionPrimaryFormat.JPEG
    "image/heic", "image/heif" -> MotionPrimaryFormat.HEIC
    "image/avif" -> MotionPrimaryFormat.AVIF
    else -> MotionPrimaryFormat.UNKNOWN
}

private const val CAMERA_NAMESPACE = "http://ns.google.com/photos/1.0/camera/"
private const val CONTAINER_NAMESPACE = "http://ns.google.com/photos/1.0/container/"
private const val ITEM_NAMESPACE = "http://ns.google.com/photos/1.0/container/item/"
private const val RDF_NAMESPACE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
private const val ACCESS_EXTERNAL_DTD =
    "http://javax.xml.XMLConstants/property/accessExternalDTD"
private const val ACCESS_EXTERNAL_SCHEMA =
    "http://javax.xml.XMLConstants/property/accessExternalSchema"
private val LEGACY_PROPERTY_NAMES = setOf(
    "MicroVideo",
    "MicroVideoVersion",
    "MicroVideoOffset",
    "MicroVideoPresentationTimestampUs",
)
private val KNOWN_NAMESPACE_URIS = listOf(
    CAMERA_NAMESPACE,
    CONTAINER_NAMESPACE,
    ITEM_NAMESPACE,
)
private val KNOWN_PROPERTY_NAMES = listOf(
    "MotionPhoto",
    "MotionPhotoVersion",
    "MotionPhotoPresentationTimestampUs",
) + LEGACY_PROPERTY_NAMES
private val IMAGE_MIME_TYPES = setOf("image/jpeg", "image/heic", "image/avif")
private val VIDEO_MIME_TYPES = setOf("video/mp4", "video/quicktime")
private val ALL_ITEM_MIME_TYPES = IMAGE_MIME_TYPES + VIDEO_MIME_TYPES
private val ALLOWED_SEMANTICS = setOf("Primary", "GainMap", "MotionPhoto")
private val PRINTABLE_ASCII = 0x20..0x7e
private const val FTYP_BOX_TYPE = "ftyp"
private const val MPVD_BOX_TYPE = "mpvd"
private const val MAX_XMP_BYTES = 1_048_576
private const val MAX_CONTAINER_ITEMS = 32
private const val MAX_DIAGNOSTIC_ENTRIES = 48
private const val MAX_DIAGNOSTIC_VALUE_CHARS = 160
private const val MIN_VIDEO_BYTES = 16L
private const val JPEG_SIGNATURE_BYTES = 3
private const val STANDARD_BOX_HEADER_BYTES = 8
private const val LARGE_BOX_HEADER_BYTES = 16
private const val FTYP_PAYLOAD_MIN_BYTES = 8
private const val MPVD_HEADER_BYTES = 8
private const val ISOBMFF_PROBE_BYTES = 64
private const val UINT32_MAX = 0xffff_ffffL
