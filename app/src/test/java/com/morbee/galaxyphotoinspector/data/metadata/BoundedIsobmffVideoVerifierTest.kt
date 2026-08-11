package com.morbee.galaxyphotoinspector.data.metadata

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedIsobmffVideoVerifierTest {
    @Test
    fun exactVideoTrackHierarchyIsConfirmedWithoutReadingMdatPayload() {
        val bytes = video("vide", mdatPayloadBytes = 1_024)
        val reader = RecordingReader(bytes)

        val result = BoundedIsobmffVideoVerifier.verify(reader, 0L, bytes.size.toLong())

        assertTrue(result.structureValid)
        assertTrue(result.videoTrackConfirmed)
        assertTrue(reader.maximumReadSize <= 16)
    }

    @Test
    fun missingTrackAndAudioOnlyTrackFailClosed() {
        val withoutTrack = topLevel(ftyp(), box("moov"), box("mdat"))
        val audio = video("soun")

        assertFalse(verify(withoutTrack).structureValid)
        assertFalse(verify(withoutTrack).videoTrackConfirmed)
        assertFalse(verify(audio).structureValid)
        assertFalse(verify(audio).videoTrackConfirmed)
    }

    @Test
    fun videHandlerOutsideMoovTrakMdiaHierarchyIsNotEvidence() {
        val fake = topLevel(
            ftyp(),
            box("moov", box("hdlr", ByteArray(8) + "vide".encodeToByteArray())),
            box("mdat"),
        )

        val result = verify(fake)

        assertFalse(result.structureValid)
        assertFalse(result.videoTrackConfirmed)
    }

    @Test
    fun malformedAndOverflowingBoxSizesFailClosed() {
        val beyondRegion = ftyp() + header(4_096L, "moov") + box("mdat")
        val unsignedLargeOverflow = byteArrayOf(
            0, 0, 0, 1,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            0x80.toByte(), 0, 0, 0, 0, 0, 0, 1,
        )

        assertFalse(verify(beyondRegion).structureValid)
        assertFalse(verify(unsignedLargeOverflow).structureValid)
    }

    private fun verify(bytes: ByteArray) = BoundedIsobmffVideoVerifier.verify(
        RecordingReader(bytes),
        0L,
        bytes.size.toLong(),
    )
}

private class RecordingReader(private val bytes: ByteArray) : DiagnosticRandomAccessReader {
    var maximumReadSize = 0
        private set

    override fun readAt(offset: Long, byteCount: Int): ByteArray? {
        maximumReadSize = maxOf(maximumReadSize, byteCount)
        if (offset < 0L || byteCount < 0 || offset >= bytes.size) return null
        return bytes.copyOfRange(offset.toInt(), minOf(bytes.size, offset.toInt() + byteCount))
    }
}

private fun video(handler: String, mdatPayloadBytes: Int = 0): ByteArray = topLevel(
    ftyp(),
    box(
        "moov",
        box("trak", box("mdia", box("hdlr", ByteArray(8) + handler.encodeToByteArray()))),
    ),
    box("mdat", ByteArray(mdatPayloadBytes)),
)

private fun ftyp() = box("ftyp", "mp42isom".encodeToByteArray())

private fun topLevel(vararg boxes: ByteArray): ByteArray =
    boxes.fold(byteArrayOf()) { result, bytes -> result + bytes }

private fun box(type: String, payload: ByteArray = byteArrayOf()): ByteArray =
    header((8 + payload.size).toLong(), type) + payload

private fun header(size: Long, type: String): ByteArray = ByteArray(8).also { bytes ->
    repeat(4) { index -> bytes[index] = (size ushr ((3 - index) * 8)).toByte() }
    type.encodeToByteArray().copyInto(bytes, 4)
}
