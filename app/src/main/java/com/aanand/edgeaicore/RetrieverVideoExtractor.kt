package com.aanand.edgeaicore

import java.io.File

/**
 * The rules for taking frames from an MP4: the container must be `video/mp4`, it must have a length, and every frame the
 * sampling plan asks for must exist (none is skipped, so the engine gets as many images as the plan gave). The platform
 * part is behind [VideoReaderFactory]. Anything but [VideoUnsupportedException] that the reader throws is not caught.
 */
class RetrieverVideoExtractor(private val readers: VideoReaderFactory) : VideoFrameExtractor {
    override fun extract(file: File, maxFrames: Int): List<ByteArray> =
        readers.open(file).use { reader ->
            if (reader.mimeType != MIME_MP4) throw VideoUnsupportedException()
            val times = VideoSampling.frameTimesMs(reader.durationMs ?: 0L, maxFrames)
            if (times.isEmpty()) throw VideoUnsupportedException()
            times.map { reader.frameAt(it) ?: throw VideoUnsupportedException() }
        }

    companion object {
        const val MIME_MP4 = "video/mp4"
    }
}
