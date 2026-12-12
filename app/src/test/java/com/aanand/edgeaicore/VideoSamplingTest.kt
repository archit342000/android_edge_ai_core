package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoSamplingTest {
    @Test
    fun aFiveSecondVideoGivesOneFramePerSecondFromTheStart() {
        assertEquals(listOf(0L, 1000L, 2000L, 3000L, 4000L), VideoSampling.frameTimesMs(5000, 16))
    }

    @Test
    fun aVeryShortVideoGivesOneFrameAtTheStart() {
        assertEquals(listOf(0L), VideoSampling.frameTimesMs(1, 16))
        assertEquals(listOf(0L), VideoSampling.frameTimesMs(999, 16))
    }

    @Test
    fun aVideoOfSixteenSecondsOrLessKeepsOneFramePerSecond() {
        assertEquals(16, VideoSampling.frameTimesMs(16_000, 16).size)
        assertEquals((0L..15L).map { it * 1000 }, VideoSampling.frameTimesMs(16_000, 16))
    }

    @Test
    fun aLongerVideoGivesTheCapSpreadEvenlyOverItsWholeLength() {
        for (duration in listOf(17_000L, 40_000L, 3_600_000L)) {
            val times = VideoSampling.frameTimesMs(duration, 16)
            assertEquals(duration.toString(), 16, times.size)
            assertEquals(0L, times.first())
            assertEquals(times.sorted().distinct(), times)
            assertTrue(times.last() < duration)
        }
        assertEquals(listOf(0L, 2500L, 5000L, 7500L), VideoSampling.frameTimesMs(10_000, 4))
    }

    @Test
    fun theCapIsRespected() {
        assertEquals(8, VideoSampling.frameTimesMs(40_000, 8).size)
        assertEquals(3, VideoSampling.frameTimesMs(3_000, 8).size)
    }

    @Test
    fun noDurationOrNoRoomGivesNoFrames() {
        assertTrue(VideoSampling.frameTimesMs(0, 16).isEmpty())
        assertTrue(VideoSampling.frameTimesMs(-5, 16).isEmpty())
        assertTrue(VideoSampling.frameTimesMs(5000, 0).isEmpty())
    }

    @Test
    fun anItemSharesItsFramesBetweenItsVideos() {
        assertEquals(16, VideoSampling.framesPerVideo(1))
        assertEquals(8, VideoSampling.framesPerVideo(2))
        assertEquals(5, VideoSampling.framesPerVideo(3))
        assertEquals(4, VideoSampling.framesPerVideo(4))
        assertEquals(16, VideoSampling.framesPerVideo(0))
    }
}
