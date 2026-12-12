package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingModelEngineTest {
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
}
