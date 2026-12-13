package com.aanand.edgeaicore

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** How a vector is written for `encoding_format: "base64"`. */
object EmbeddingEncoding {
    /**
     * The values as IEEE-754 float32, little-endian, packed with no separator or header, in standard base64 (RFC 4648
     * alphabet, `=` padding, no line breaks). `java.util.Base64`, not `android.util.Base64`, which is null in unit tests.
     */
    fun toBase64(vector: FloatArray): String {
        val buffer = ByteBuffer.allocate(vector.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asFloatBuffer().put(vector)
        return Base64.getEncoder().encodeToString(buffer.array())
    }
}
