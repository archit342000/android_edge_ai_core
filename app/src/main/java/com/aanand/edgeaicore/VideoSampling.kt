package com.aanand.edgeaicore

/**
 * How a video is turned into frames for an embedding (the app's own method, not LiteRT-LM's, which takes no video):
 * one frame per second from the start, or, when that is more than the cap, the cap's worth of frames spread evenly over
 * the whole length. Plain Kotlin, no Android classes.
 */
object VideoSampling {
    /** The most frames one `input` item holds, over all its videos. */
    const val MAX_FRAMES_PER_ITEM = 16

    /** The vision tokens one frame costs (`EmbeddingOptions.visionTokensPerImage`), so 16 frames use half of the 1024 tokens of an item. */
    const val VISION_TOKENS_PER_FRAME = 32

    /** The longest side of a frame handed to the engine, in pixels. */
    const val MAX_FRAME_EDGE_PX = 512

    /** The most video parts one request holds: each takes the model for about as long as 16 frames. */
    const val MAX_VIDEOS_PER_REQUEST = 4

    private const val MS_PER_SECOND = 1000L

    /** The frames each of [videosInItem] videos in one item may have, so the item never holds more than [MAX_FRAMES_PER_ITEM]. */
    fun framesPerVideo(videosInItem: Int): Int = (MAX_FRAMES_PER_ITEM / videosInItem.coerceAtLeast(1)).coerceAtLeast(1)

    /**
     * The times, in milliseconds from the start, of the frames to take from a video of [durationMs]: none for a duration of
     * 0 or less. At most [maxFrames]; each time is below the duration.
     */
    fun frameTimesMs(durationMs: Long, maxFrames: Int): List<Long> {
        if (durationMs <= 0 || maxFrames <= 0) return emptyList()
        val last = durationMs - 1
        val seconds = (durationMs + MS_PER_SECOND - 1) / MS_PER_SECOND
        return if (seconds <= maxFrames) {
            (0 until seconds).map { minOf(it * MS_PER_SECOND, last) }
        } else {
            (0 until maxFrames.toLong()).map { minOf(it * durationMs / maxFrames, last) }
        }
    }
}
