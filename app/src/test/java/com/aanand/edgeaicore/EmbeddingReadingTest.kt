package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The embedding log lines: how many numbers, the length to 3 places, the time, the cosine to 2; never the numbers (hand-off screen `tests-embedding`). */
class EmbeddingReadingTest {
    private val template = "Embed text: %1\$s, %2\$,d numbers, length %3\$s, in %4\$,d ms"

    private fun answer(vararg v: Double) = """{"object":"list","data":[{"object":"embedding","index":0,"embedding":[${v.joinToString(",")}]}],"model":"m"}"""

    @Test
    fun aUnitVectorReadsLengthOnePointZeroZeroZero() {
        val r = EmbeddingReading.parse(answer(0.6, 0.8))!!
        assertEquals(2, r.count)
        assertEquals("Embed text: emb, 2 numbers, length 1.000, in 31 ms", r.logLine(template, "emb", 31))
    }

    @Test
    fun theLengthIsGivenToThreePlaces() {
        val r = EmbeddingReading.parse(answer(1.0, 1.0))!!
        assertEquals("x: 2 numbers, length 1.414, in 1,412 ms", r.logLine("%1\$s: %2\$,d numbers, length %3\$s, in %4\$,d ms", "x", 1412))
    }

    @Test
    fun theLineHoldsNoVectorValue() {
        val r = EmbeddingReading.parse(answer(0.123456, 0.654321))!!
        val line = r.logLine(template, "emb", 5)
        assertFalse(line.contains("0.123"))
        assertFalse(line.contains("0.654"))
    }

    @Test
    fun theCosineOfTwoVectors() {
        val a = EmbeddingReading.parse(answer(1.0, 0.0))!!
        val b = EmbeddingReading.parse(answer(0.6, 0.8))!!
        assertEquals(0.6, a.cosine(b)!!, 1e-6)
        assertEquals("Text and image alike: 0.60", EmbeddingReading.alikeLine(StringResources.get("strings_tests.xml", "log_alike"), a.cosine(b)!!))
        assertEquals("Text and image alike: 0.62", EmbeddingReading.alikeLine("Text and image alike: %1\$s", 0.6249))
    }

    @Test
    fun vectorsOfDifferentSizesHaveNoCosine() {
        assertNull(EmbeddingReading.parse(answer(1.0, 0.0))!!.cosine(EmbeddingReading.parse(answer(1.0))!!))
        assertNull(EmbeddingReading.parse(answer(0.0, 0.0))!!.cosine(EmbeddingReading.parse(answer(0.0, 0.0))!!))
    }

    @Test
    fun anAnswerWithoutAFloatVectorIsNotRead() {
        assertNull(EmbeddingReading.parse("not json"))
        assertNull(EmbeddingReading.parse("""{"error":{"message":"x"}}"""))
        assertNull(EmbeddingReading.parse("""{"data":[{"embedding":"AACAPw=="}]}"""))
        assertNull(EmbeddingReading.parse("""{"data":[]}"""))
        assertNotNull(EmbeddingReading.parse(answer(1.0)))
    }
}
