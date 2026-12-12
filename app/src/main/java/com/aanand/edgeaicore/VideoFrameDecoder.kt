package com.aanand.edgeaicore

/** Turns the bytes of a video into PNG frames. Blocking: run it off the main thread. */
interface VideoFrameDecoder {
    /**
     * At most [maxFrames] frames of [video] in time order, each a PNG.
     *
     * @throws VideoUnsupportedException when the bytes are not a video the phone can decode
     */
    fun frames(video: ByteArray, maxFrames: Int): List<ByteArray>

    companion object {
        /** A decoder that decodes nothing: every video is refused. For a server built without one. */
        val NONE: VideoFrameDecoder = object : VideoFrameDecoder {
            override fun frames(video: ByteArray, maxFrames: Int): List<ByteArray> = throw VideoUnsupportedException()
        }
    }
}
