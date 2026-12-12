package com.aanand.edgeaicore

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Decodes a video through a temporary file in [dir]: the bytes are written, [extractor] reads the frames, and the file is
 * deleted whatever happens. The first call also removes files an earlier process left behind (older than
 * [TempVideoFile.STALE_AFTER_MS]); that runs on the caller's thread, which is off the main thread (the embedding model's slot).
 * One decoder serves every embedding model, so the once-only flag is atomic.
 */
class MediaVideoFrameDecoder(
    private val dir: File,
    private val extractor: VideoFrameExtractor,
    private val clock: () -> Long = System::currentTimeMillis
) : VideoFrameDecoder {
    private val purged = AtomicBoolean(false)

    override fun frames(video: ByteArray, maxFrames: Int): List<ByteArray> {
        if (purged.compareAndSet(false, true)) TempVideoFile.purgeStale(dir, clock())
        return TempVideoFile.use(video, dir) { extractor.extract(it, maxFrames) }
    }
}
