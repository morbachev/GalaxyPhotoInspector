package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException

internal data class MotionPhotoResult(
    val status: MotionPhotoStatus,
    val estimatedStillBytes: Long? = null,
    val estimatedMotionBytes: Long? = null,
)

private data class MotionPhotoLayout(
    val primaryMime: String,
    val primaryPadding: Long?,
    val motionMime: String,
    val motionLengthBytes: Long,
)

private sealed interface XmpMotionMetadata {
    data object Absent : XmpMotionMetadata
    data object Disabled : XmpMotionMetadata
    data object LegacyOnly : XmpMotionMetadata
    data object Invalid : XmpMotionMetadata
    data class Candidate(val layout: MotionPhotoLayout) : XmpMotionMetadata
}

private object MotionPhotoXmpParser {
    fun parse(xmp: ByteArray?): XmpMotionMetadata {
        if (xmp == null) return XmpMotionMetadata.Absent
        if (xmp.isEmpty() || xmp.size > MAX_XMP_BYTES) return XmpMotionMetadata.Invalid
        if (containsForbiddenXmlDeclaration(xmp)) return XmpMotionMetadata.Invalid

        val document = try {
            secureDocumentBuilderFactory()
                .newDocumentBuilder()
                .apply { setErrorHandler(ThrowingXmlErrorHandler) }
                .parse(ByteArrayInputStream(xmp))
        } catch (_: Exception) {
            return XmpMotionMetadata.Invalid
        }

        val motionValues = document.propertyValues(CAMERA_NAMESPACE, "MotionPhoto")
        if (motionValues.isEmpty()) {
            val hasLegacyProperty = LEGACY_PROPERTY_NAMES.any { localName ->
                document.propertyValues(CAMERA_NAMESPACE, localName).isNotEmpty()
            }
            return when {
                hasLegacyProperty -> XmpMotionMetadata.LegacyOnly
                document.elements(CONTAINER_NAMESPACE, "Directory").isNotEmpty() ->
                    XmpMotionMetadata.Invalid
                else -> XmpMotionMetadata.Absent
            }
        }
        if (motionValues.size != 1) return XmpMotionMetadata.Invalid
        if (motionValues.single() != "1") return XmpMotionMetadata.Disabled

        val versionValues = document.propertyValues(CAMERA_NAMESPACE, "MotionPhotoVersion")
        if (versionValues != listOf("1")) return XmpMotionMetadata.Invalid

        val layout = parseLayout(document) ?: return XmpMotionMetadata.Invalid
        return XmpMotionMetadata.Candidate(layout)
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
            val itemElement = listItem.directChildElements().singleOrNull() ?: return null
            if (itemElement.namespaceURI != CONTAINER_NAMESPACE || itemElement.localName != "Item") {
                return null
            }
            itemElement.toContainerItem() ?: return null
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

        val padding = when (primary.mime) {
            "image/jpeg" -> primary.padding?.takeIf { it > 0L }
                ?: if (primary.padding == null) null else return null
            "image/heic", "image/avif" -> primary.padding?.takeIf { it == MPVD_HEADER_BYTES.toLong() }
                ?: return null
            else -> return null
        }
        return MotionPhotoLayout(
            primaryMime = primary.mime,
            primaryPadding = padding,
            motionMime = motion.mime,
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

internal object MotionPhotoDetector {
    fun detect(
        xmp: ByteArray?,
        fileMimeType: String,
        fileSizeBytes: Long?,
        readAt: (offset: Long, byteCount: Int) -> ByteArray?,
    ): MotionPhotoResult {
        val metadata = MotionPhotoXmpParser.parse(xmp)
        when (metadata) {
            XmpMotionMetadata.Absent, XmpMotionMetadata.Disabled ->
                return MotionPhotoResult(MotionPhotoStatus.NOT_MOTION)
            XmpMotionMetadata.Invalid, XmpMotionMetadata.LegacyOnly ->
                return MotionPhotoResult(MotionPhotoStatus.UNKNOWN)
            is XmpMotionMetadata.Candidate -> Unit
        }

        val layout = metadata.layout
        if (fileMimeType != layout.primaryMime) {
            return MotionPhotoResult(MotionPhotoStatus.UNKNOWN)
        }
        val fileSize = fileSizeBytes?.takeIf { it > 0L }
            ?: return MotionPhotoResult(MotionPhotoStatus.UNKNOWN)
        val motionBytes = layout.motionLengthBytes
        if (motionBytes < MIN_VIDEO_BYTES || motionBytes >= fileSize) {
            return MotionPhotoResult(MotionPhotoStatus.UNKNOWN)
        }
        val videoStart = fileSize - motionBytes

        val primaryStructureIsValid = when (layout.primaryMime) {
            "image/jpeg" -> hasJpegStart(readAt)
            "image/heic", "image/avif" ->
                hasIsoBmffFileTypeAt(0L, fileSize, readAt) &&
                    hasMotionPhotoVideoDataBox(videoStart, motionBytes, readAt)
            else -> false
        }
        if (!primaryStructureIsValid ||
            !hasIsoBmffFileTypeAt(videoStart, motionBytes, readAt)
        ) {
            return MotionPhotoResult(MotionPhotoStatus.UNKNOWN)
        }

        return MotionPhotoResult(
            status = MotionPhotoStatus.MOTION,
            estimatedStillBytes = videoStart,
            estimatedMotionBytes = motionBytes,
        )
    }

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
        isExpandEntityReferences = false
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { setAttribute(ACCESS_EXTERNAL_DTD, "") }
        runCatching { setAttribute(ACCESS_EXTERNAL_SCHEMA, "") }
    }

private fun containsForbiddenXmlDeclaration(bytes: ByteArray): Boolean {
    val ascii = bytes.toString(Charsets.UTF_8).uppercase()
    return "<!DOCTYPE" in ascii || "<!ENTITY" in ascii
}

private object ThrowingXmlErrorHandler : ErrorHandler {
    override fun warning(exception: SAXParseException) = Unit
    override fun error(exception: SAXParseException) = throw exception
    override fun fatalError(exception: SAXParseException) = throw exception
}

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
private val IMAGE_MIME_TYPES = setOf("image/jpeg", "image/heic", "image/avif")
private val VIDEO_MIME_TYPES = setOf("video/mp4", "video/quicktime")
private val ALL_ITEM_MIME_TYPES = IMAGE_MIME_TYPES + VIDEO_MIME_TYPES
private val ALLOWED_SEMANTICS = setOf("Primary", "GainMap", "MotionPhoto")
private val PRINTABLE_ASCII = 0x20..0x7e
private const val FTYP_BOX_TYPE = "ftyp"
private const val MPVD_BOX_TYPE = "mpvd"
private const val MAX_XMP_BYTES = 1_048_576
private const val MAX_CONTAINER_ITEMS = 32
private const val MIN_VIDEO_BYTES = 16L
private const val JPEG_SIGNATURE_BYTES = 3
private const val STANDARD_BOX_HEADER_BYTES = 8
private const val LARGE_BOX_HEADER_BYTES = 16
private const val FTYP_PAYLOAD_MIN_BYTES = 8
private const val MPVD_HEADER_BYTES = 8
private const val ISOBMFF_PROBE_BYTES = 64
private const val UINT32_MAX = 0xffff_ffffL
