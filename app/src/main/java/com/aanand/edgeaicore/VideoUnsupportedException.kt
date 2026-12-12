package com.aanand.edgeaicore

/** A video the phone cannot turn into frames (not an MP4 it can decode): a 400 `unsupported_input` for the request. */
class VideoUnsupportedException(cause: Throwable? = null) : Exception(MESSAGE, cause) {
    companion object {
        /** The fixed message of the 400. */
        const val MESSAGE = "Video must be an MP4 the phone can decode"
    }
}
