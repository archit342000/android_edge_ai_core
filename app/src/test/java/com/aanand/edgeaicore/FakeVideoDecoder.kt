package com.aanand.edgeaicore

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A video decoder for tests: gives [frames] one-byte frames (at most the cap asked for), numbered from 0, records every call,
 * can block on a [gate], and can fail.
 */
class FakeVideoDecoder(
    private val frames: Int = 5,
    private val gate: CountDownLatch? = null,
    private val failure: Exception? = null
) : VideoFrameDecoder {
    val videos = CopyOnWriteArrayList<ByteArray>()
    val maxFramesAsked = CopyOnWriteArrayList<Int>()

    override fun frames(video: ByteArray, maxFrames: Int): List<ByteArray> {
        videos.add(video)
        maxFramesAsked.add(maxFrames)
        gate?.await(10, TimeUnit.SECONDS)
        failure?.let { throw it }
        return (0 until minOf(frames, maxFrames)).map { byteArrayOf(it.toByte()) }
    }
}
