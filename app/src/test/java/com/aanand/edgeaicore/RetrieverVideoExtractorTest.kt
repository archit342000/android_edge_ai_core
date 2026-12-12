package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RetrieverVideoExtractorTest {
    private class FakeReader(
        override val mimeType: String? = "video/mp4",
        override val durationMs: Long? = 5000,
        private val missingAt: Set<Long> = emptySet(),
        private val failure: RuntimeException? = null
    ) : VideoReader {
        val asked = mutableListOf<Long>()
        var closed = false
        override fun frameAt(timeMs: Long): ByteArray? {
            failure?.let { throw it }
            asked += timeMs
            return if (timeMs in missingAt) null else byteArrayOf((timeMs / 1000).toByte())
        }
        override fun close() {
            closed = true
        }
    }

    private fun extract(reader: FakeReader, max: Int = 16): List<ByteArray> =
        RetrieverVideoExtractor(object : VideoReaderFactory {
            override fun open(file: File): VideoReader = reader
        }).extract(File("unused"), max)

    private fun assertUnsupported(reader: FakeReader) {
        try {
            extract(reader)
            throw AssertionError("expected VideoUnsupportedException")
        } catch (e: VideoUnsupportedException) {
            assertTrue(reader.closed)
        }
    }

    @Test
    fun aFiveSecondMp4GivesFiveFramesReadAtTheSecondsInOrder() {
        val reader = FakeReader()
        val frames = extract(reader)
        assertEquals(listOf(0L, 1000L, 2000L, 3000L, 4000L), reader.asked)
        assertEquals(listOf(0, 1, 2, 3, 4), frames.map { it[0].toInt() })
        assertTrue(reader.closed)
    }

    @Test
    fun theCapLimitsTheFrames() {
        assertEquals(2, extract(FakeReader(durationMs = 40_000), max = 2).size)
    }

    @Test
    fun anotherContainerNoLengthANullFrameOrAnOpenFailureIsUnsupported() {
        assertUnsupported(FakeReader(mimeType = "video/webm"))
        assertUnsupported(FakeReader(mimeType = null))
        assertUnsupported(FakeReader(durationMs = 0))
        assertUnsupported(FakeReader(durationMs = null))
        assertUnsupported(FakeReader(missingAt = setOf(3000L)))
        try {
            RetrieverVideoExtractor(object : VideoReaderFactory {
                override fun open(file: File): VideoReader = throw VideoUnsupportedException()
            }).extract(File("unused"), 4)
            throw AssertionError("expected VideoUnsupportedException")
        } catch (e: VideoUnsupportedException) {
            // expected
        }
    }

    @Test
    fun anUnexpectedReaderFailureIsNotMappedButTheReaderIsClosed() {
        val reader = FakeReader(failure = IllegalStateException("bug"))
        try {
            extract(reader)
            throw AssertionError("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals("bug", e.message)
        }
        assertTrue(reader.closed)
    }
}
