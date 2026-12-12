package com.aanand.edgeaicore

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * [VideoReader] over Android's [MediaMetadataRetriever]. A retriever call that throws a RuntimeException (the documented
 * failure for media it cannot read) is logged by class and becomes [VideoUnsupportedException]. The one Android adapter of
 * the video path: a unit test cannot run it, so it is checked on a device.
 */
class MediaMetadataRetrieverReader private constructor(private val retriever: MediaMetadataRetriever) : VideoReader {
    override val mimeType: String? get() = guarded { retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) }

    override val durationMs: Long? get() = guarded { retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() }

    override fun frameAt(timeMs: Long): ByteArray? = guarded {
        val frame = retriever.getFrameAtTime(timeMs * MICROS_PER_MS, MediaMetadataRetriever.OPTION_CLOSEST) ?: return@guarded null
        val scale = minOf(1f, VideoSampling.MAX_FRAME_EDGE_PX.toFloat() / maxOf(frame.width, frame.height))
        val sized = if (scale < 1f) {
            Bitmap.createScaledBitmap(frame, maxOf(1, (frame.width * scale).toInt()), maxOf(1, (frame.height * scale).toInt()), true)
        } else frame
        try {
            ByteArrayOutputStream().also { sized.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }.toByteArray()
        } finally {
            if (sized !== frame) sized.recycle()
            frame.recycle()
        }
    }

    override fun close() = retriever.release()

    companion object Factory : VideoReaderFactory {
        private const val TAG = "VideoReader"
        private const val MICROS_PER_MS = 1000L

        /** PNG ignores the quality. */
        private const val PNG_QUALITY = 100

        override fun open(file: File): VideoReader {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
            } catch (e: RuntimeException) {
                retriever.release()
                Log.w(TAG, "The video could not be opened: ${e.javaClass.simpleName}")
                throw VideoUnsupportedException(e)
            }
            return MediaMetadataRetrieverReader(retriever)
        }

        private inline fun <T> guarded(call: () -> T): T = try {
            call()
        } catch (e: RuntimeException) {
            Log.w(TAG, "The video could not be read: ${e.javaClass.simpleName}")
            throw VideoUnsupportedException(e)
        }
    }
}
