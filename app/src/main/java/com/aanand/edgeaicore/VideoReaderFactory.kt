package com.aanand.edgeaicore

import java.io.File

/** Opens a video file for reading. */
interface VideoReaderFactory {
    /** @throws VideoUnsupportedException when the file cannot be opened as a video */
    fun open(file: File): VideoReader
}
