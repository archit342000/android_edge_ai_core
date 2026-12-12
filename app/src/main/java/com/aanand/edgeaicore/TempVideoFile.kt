package com.aanand.edgeaicore

import java.io.File

/** A video written to a temporary file in the app's cache folder for the platform's retriever, which reads files. */
object TempVideoFile {
    const val PREFIX = "video-"
    const val SUFFIX = ".mp4"

    /** A file this old is left over from a process that was killed. */
    const val STALE_AFTER_MS = 10L * 60 * 1000

    /** Writes [bytes] to a new file in [dir] (created when missing), runs [block] on it and deletes it however [block] ends. */
    fun <T> use(bytes: ByteArray, dir: File, block: (File) -> T): T {
        dir.mkdirs()
        val file = File.createTempFile(PREFIX, SUFFIX, dir)
        try {
            file.writeBytes(bytes)
            return block(file)
        } finally {
            file.delete()
        }
    }

    /** Deletes the files of [dir] made by [use] that are older than [STALE_AFTER_MS] at [nowMs]; returns how many. Nothing for a missing folder. */
    fun purgeStale(dir: File, nowMs: Long): Int =
        dir.listFiles().orEmpty()
            .filter { it.name.startsWith(PREFIX) && it.name.endsWith(SUFFIX) && nowMs - it.lastModified() > STALE_AFTER_MS }
            .count { it.delete() }
}
