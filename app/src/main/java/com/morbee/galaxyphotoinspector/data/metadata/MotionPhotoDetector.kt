package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import java.nio.charset.StandardCharsets

internal data class MotionPhotoEvidence(
    val hasMotionDeclaration: Boolean,
    val explicitlyDisabled: Boolean,
    val videoLengthBytes: Long?,
)

internal data class MotionPhotoResult(
    val status: MotionPhotoStatus,
    val estimatedStillBytes: Long? = null,
    val estimatedMotionBytes: Long? = null,
)

internal object MotionPhotoXmpParser {
    fun parse(xmp: ByteArray?): MotionPhotoEvidence {
        if (xmp == null) return MotionPhotoEvidence(false, false, null)
        if (xmp.size > MAX_XMP_BYTES) return MotionPhotoEvidence(true, false, null)
        val text = xmp.toString(StandardCharsets.UTF_8)
        val allAttributes = ATTRIBUTE_REGEX.findAll(text).map { match ->
            match.groupValues[1].substringAfter(':') to (match.groupValues[2] + match.groupValues[3])
        }.toList()
        val motionValues = allAttributes
            .filter { it.first == "MotionPhoto" }
            .map { it.second.trim() } + elementValues(text, "MotionPhoto")
        val microVideoValues = allAttributes
            .filter { it.first == "MicroVideo" }
            .map { it.second.trim() } + elementValues(text, "MicroVideo")
        val explicitlyDisabled = motionValues.any { it.toLongOrNull() == 0L }
        val declaredByCamera = motionValues.any { it.toLongOrNull() == 1L } ||
            microVideoValues.any { it.toLongOrNull() == 1L }

        var containerLength: Long? = null
        var hasMotionItem = false
        START_TAG_REGEX.findAll(text).forEach { tagMatch ->
            val attributes = ATTRIBUTE_REGEX.findAll(tagMatch.value).associate { match ->
                match.groupValues[1].substringAfter(':') to
                    (match.groupValues[2] + match.groupValues[3]).trim()
            }
            if (attributes["Semantic"].equals("MotionPhoto", ignoreCase = true)) {
                hasMotionItem = true
                containerLength = attributes["Length"]?.toLongOrNull()?.takeIf { it > 0L }
            }
        }
        val legacyOffset = allAttributes.firstOrNull { it.first == "MicroVideoOffset" }
            ?.second
            ?.trim()
            ?.toLongOrNull()
            ?.takeIf { it > 0L }

        return MotionPhotoEvidence(
            hasMotionDeclaration = declaredByCamera || hasMotionItem,
            explicitlyDisabled = explicitlyDisabled,
            videoLengthBytes = containerLength ?: legacyOffset,
        )
    }

    private fun elementValues(text: String, localName: String): List<String> =
        ELEMENT_REGEX.findAll(text).mapNotNull { match ->
            if (match.groupValues[1].substringAfter(':') == localName) {
                match.groupValues[2].trim()
            } else {
                null
            }
        }.toList()
}

internal object MotionPhotoDetector {
    fun detect(
        xmp: ByteArray?,
        fileSizeBytes: Long?,
        readAt: (offset: Long, byteCount: Int) -> ByteArray?,
    ): MotionPhotoResult {
        val evidence = MotionPhotoXmpParser.parse(xmp)
        if (evidence.explicitlyDisabled) {
            return MotionPhotoResult(MotionPhotoStatus.NOT_MOTION)
        }
        if (!evidence.hasMotionDeclaration) {
            return MotionPhotoResult(MotionPhotoStatus.NOT_MOTION)
        }
        val fileSize = fileSizeBytes ?: return MotionPhotoResult(MotionPhotoStatus.UNKNOWN)
        val motionBytes = evidence.videoLengthBytes
            ?.takeIf { it in MIN_VIDEO_BYTES..fileSize }
            ?: return MotionPhotoResult(MotionPhotoStatus.UNKNOWN)
        val videoStart = fileSize - motionBytes
        val signature = readAt(videoStart, SIGNATURE_BYTES)
            ?: return MotionPhotoResult(MotionPhotoStatus.UNKNOWN)
        if (!containsIsoBmffFileType(signature)) {
            return MotionPhotoResult(MotionPhotoStatus.UNKNOWN)
        }
        return MotionPhotoResult(
            status = MotionPhotoStatus.MOTION,
            estimatedStillBytes = videoStart,
            estimatedMotionBytes = motionBytes,
        )
    }

    internal fun containsIsoBmffFileType(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        for (index in 4..minOf(bytes.lastIndex - 3, MAX_FTYP_INDEX)) {
            if (bytes[index] == 'f'.code.toByte() &&
                bytes[index + 1] == 't'.code.toByte() &&
                bytes[index + 2] == 'y'.code.toByte() &&
                bytes[index + 3] == 'p'.code.toByte()
            ) {
                return true
            }
        }
        return false
    }
}

private val ATTRIBUTE_REGEX = Regex(
    """([A-Za-z_][\w.-]*(?::[A-Za-z_][\w.-]*)?)\s*=\s*(?:\"([^\"]*)\"|'([^']*)')"""
)
private val START_TAG_REGEX = Regex("""<[^!?/][^>]*>""")
private val ELEMENT_REGEX = Regex(
    """<([A-Za-z_][\w.-]*(?::[A-Za-z_][\w.-]*)?)[^>]*>\s*([^<]+)\s*</\1\s*>"""
)
private const val MAX_XMP_BYTES = 1_048_576
private const val MIN_VIDEO_BYTES = 12L
private const val SIGNATURE_BYTES = 64
private const val MAX_FTYP_INDEX = 48
