package com.aanand.edgeaicore

import java.io.File

/** Reads the frames of a video file. Blocking. */
interface VideoFrameExtractor {
    /**
     * At most [maxFrames] PNG frames of [file], in time order.
     *
     * @throws VideoUnsupportedException when the file is not a video the phone can decode
     */
    fun extract(file: File, maxFrames: Int): List<ByteArray>
}
