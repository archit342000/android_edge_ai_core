package com.aanand.edgeaicore

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class EmbeddingEncodingTest {
    @Test
    fun knownFloatsGiveTheKnownLittleEndianString() {
        // 1.0f = 0x3F800000, -2.5f = 0xC0200000, 0f = 0: little-endian bytes 00 00 80 3F, 00 00 20 C0, 00 00 00 00
        assertEquals("AACAPwAAIMAAAAAA", EmbeddingEncoding.toBase64(floatArrayOf(1.0f, -2.5f, 0f)))
    }

    @Test
    fun theBytesAreLittleEndianIeee754() {
        val bytes = Base64.getDecoder().decode(EmbeddingEncoding.toBase64(floatArrayOf(1.0f)))
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x80.toByte(), 0x3F), bytes)
    }

    @Test
    fun theStringIsPaddedStandardBase64WithoutLineBreaks() {
        assertEquals("AACAPw==", EmbeddingEncoding.toBase64(floatArrayOf(1.0f)))
        val long = EmbeddingEncoding.toBase64(FloatArray(768) { it / 768f })
        assertEquals(4096, long.length)
        assertFalse(long.contains("\n") || long.contains("\r"))
    }

    @Test
    fun decodingGivesTheSameValuesBack() {
        val vector = FloatArray(768) { (it - 300) / 17.5f }
        val bytes = Base64.getDecoder().decode(EmbeddingEncoding.toBase64(vector))
        val back = FloatArray(768)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(back)
        assertArrayEquals(vector, back, 0f)
    }

    @Test
    fun anEmptyVectorIsAnEmptyString() {
        assertEquals("", EmbeddingEncoding.toBase64(FloatArray(0)))
    }
}
