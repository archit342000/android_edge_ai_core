package com.aanand.edgeaicore

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MediaVideoFrameDecoderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val dir get() = File(tmp.root, "video")

    private class FakeExtractor(private val failure: Exception? = null) : VideoFrameExtractor {
        val bytesSeen = mutableListOf<ByteArray>()
        val maxFramesSeen = mutableListOf<Int>()
        override fun extract(file: File, maxFrames: Int): List<ByteArray> {
            bytesSeen += file.readBytes()
            maxFramesSeen += maxFrames
            failure?.let { throw it }
            return (0 until maxFrames).map { byteArrayOf(it.toByte()) }
        }
    }

    @Test
    fun theExtractorReadsTheExactBytesAndTheFramesComeBackInOrder() {
        val extractor = FakeExtractor()
        val frames = MediaVideoFrameDecoder(dir, extractor).frames(byteArrayOf(9, 8, 7), 3)
        assertArrayEquals(byteArrayOf(9, 8, 7), extractor.bytesSeen.single())
        assertEquals(listOf(3), extractor.maxFramesSeen)
        assertEquals(listOf(0, 1, 2), frames.map { it[0].toInt() })
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test
    fun theFileIsGoneAfterAnUnsupportedVideoAndAfterAnyOtherFailure() {
        for (failure in listOf(VideoUnsupportedException(), IllegalStateException("boom"))) {
            val decoder = MediaVideoFrameDecoder(dir, FakeExtractor(failure))
            try {
                decoder.frames(byteArrayOf(1), 2)
                throw AssertionError("expected a failure")
            } catch (e: Exception) {
                assertEquals(failure, e)
            }
            assertEquals(0, dir.listFiles()!!.size)
        }
    }

    @Test
    fun theFirstCallRemovesStaleFilesOnceAndNeverAFreshOne() {
        dir.mkdirs()
        val old = File(dir, "video-old.mp4").apply { writeBytes(byteArrayOf(1)); setLastModified(1_000L) }
        val decoder = MediaVideoFrameDecoder(dir, FakeExtractor(), clock = { 100L * 60 * 1000 })
        decoder.frames(byteArrayOf(1), 1)
        assertFalse(old.exists())
        // a later file that looks old is left alone: the purge runs once per decoder
        val later = File(dir, "video-later.mp4").apply { writeBytes(byteArrayOf(1)); setLastModified(1_000L) }
        decoder.frames(byteArrayOf(1), 1)
        assertTrue(later.exists())
    }

    @Test
    fun theNoneDecoderRefusesEveryVideo() {
        try {
            VideoFrameDecoder.NONE.frames(byteArrayOf(1), 1)
            throw AssertionError("expected VideoUnsupportedException")
        } catch (e: VideoUnsupportedException) {
            assertEquals(VideoUnsupportedException.MESSAGE, e.message)
        }
    }
}
