package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.InputData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingModelEngineTest {
    @Test
    fun theNativeOptionsCarryTheVisionCostOnlyWhenSet() {
        val plain = nativeOptions(EmbeddingRequestOptions(normalize = true, outputSize = 256))
        assertEquals(true, plain.normalize)
        assertEquals(256, plain.outputSize)
        assertEquals(null, plain.visionTokensPerImage)
        assertEquals(32, nativeOptions(EmbeddingRequestOptions(visionTokensPerImage = 32)).visionTokensPerImage)
    }

    @Test
    fun theNativeTooLongStatusIsRecognised() {
        val native = RuntimeException(
            "ComputeEmbedding failed: INVALID_ARGUMENT: ERROR: [embedding_engine_impl.cc:1619]\n" +
                "Input sequence length (2802) exceeds maximum supported signature length (1024)."
        )
        assertTrue(tooLong(native))
    }

    @Test
    fun anyOtherFailureIsNotTooLong() {
        assertFalse(tooLong(RuntimeException("ComputeEmbedding failed: INTERNAL")))
        assertFalse(tooLong(IllegalStateException()))
        assertFalse(tooLong(RuntimeException(null as String?)))
    }

    @Test
    fun aNativeTooLongFailureLeavesAsTheTooLongException() {
        val native = RuntimeException("INVALID_ARGUMENT: Input sequence length (9000) exceeds maximum supported signature length (1024).")
        val thrown = runCatching { refusingTooLong<Unit> { throw native } }.exceptionOrNull()
        assertTrue(thrown is EmbeddingInputTooLongException)
        assertSame(native, thrown!!.cause)
    }

    @Test
    fun anyOtherFailureAndASuccessPassThroughUnchanged() {
        val other = IllegalStateException("boom")
        assertSame(other, runCatching { refusingTooLong<Unit> { throw other } }.exceptionOrNull())
        assertEquals(7, refusingTooLong { 7 })
    }

    @Test
    fun aWrappedNativeFailureIsFoundThroughItsCause() {
        val inner = RuntimeException("Input sequence length (2802) exceeds maximum supported signature length (1024).")
        assertTrue(tooLong(IllegalStateException("embedding failed", inner)))
    }

    @Test
    fun theDefaultEmbedPartsServesTextOnlyItemsThroughEmbedInOneCall() {
        val engine = FakeEmbeddingEngine(dimension = 3)
        val vectors = engine.embedParts(listOf(listOf(InputData.Text("a")), listOf(InputData.Text("b"))))
        assertEquals(2, vectors.size)
        assertEquals(listOf(listOf("a", "b")), engine.calls.toList())
    }

    @Test
    fun theDefaultEmbedPartsRefusesMediaAndMultiPartItemsAndCallsNothing() {
        val engine = FakeEmbeddingEngine()
        for (items in listOf(
            listOf(listOf<InputData>(InputData.Image(byteArrayOf(1)))),
            listOf(listOf<InputData>(InputData.Audio(byteArrayOf(1)))),
            listOf(listOf<InputData>(InputData.Text("a"), InputData.Text("b")))
        )) {
            assertTrue(runCatching { engine.embedParts(items) }.exceptionOrNull() is UnsupportedOperationException)
        }
        assertTrue(engine.calls.isEmpty())
    }

    private val nativeImage = RuntimeException(
        "ComputeEmbedding failed: INVALID_ARGUMENT: ERROR: [embedding_engine_impl.cc:1662]\n" +
            "\u2514 ERROR: [embedding_engine_impl.cc:1453]\n\u2514 Failed to decode image. Reason: unknown image type"
    )
    private val nativeAudio = RuntimeException(
        "ComputeEmbedding failed: UNKNOWN: ERROR: [embedding_engine_impl.cc:1662]\n" +
            "\u2514 ERROR: [audio_preprocessor_miniaudio.cc:211]\n\u2514 Failed to initialize miniaudio decoder, error code: -10"
    )

    @Test
    fun theNativeDecodeFailuresOfAnImageAndAnAudioItemAreRecognised() {
        assertTrue(undecodableMedia(nativeImage))
        assertTrue(undecodableMedia(nativeAudio))
        assertTrue(undecodableMedia(IllegalStateException("embedding failed", nativeAudio)))
        assertFalse(undecodableMedia(RuntimeException("ComputeEmbedding failed: INTERNAL")))
        assertFalse(undecodableMedia(RuntimeException("Input sequence length (2802) exceeds maximum supported signature length (1024).")))
    }

    @Test
    fun aDecodeFailureLeavesAsTheUndecodableExceptionAndTooLongStaysTooLong() {
        for (native in listOf(nativeImage, nativeAudio)) {
            val thrown = runCatching { refusingBadInput<Unit> { throw native } }.exceptionOrNull()
            assertTrue(thrown is EmbeddingMediaUndecodableException)
            assertSame(native, thrown!!.cause)
        }
        val tooLong = RuntimeException("Input sequence length (9000) exceeds maximum supported signature length (1024).")
        assertTrue(runCatching { refusingBadInput<Unit> { throw tooLong } }.exceptionOrNull() is EmbeddingInputTooLongException)
        val other = IllegalStateException("boom")
        assertSame(other, runCatching { refusingBadInput<Unit> { throw other } }.exceptionOrNull())
        assertEquals(3, refusingBadInput { 3 })
    }
}
