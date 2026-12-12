package com.aanand.edgeaicore

/** One opened video file: the few things [RetrieverVideoExtractor] asks of the platform's retriever. */
interface VideoReader : AutoCloseable {
    /** The container's mime type, such as `video/mp4`; null when unknown. */
    val mimeType: String?

    /** The length in milliseconds; null when unknown. */
    val durationMs: Long?

    /** The PNG of the frame at [timeMs]; null when there is none. */
    fun frameAt(timeMs: Long): ByteArray?
}
