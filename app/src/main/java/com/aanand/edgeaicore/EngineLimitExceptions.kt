package com.aanand.edgeaicore

/** A request waited longer than allowed for the engine, or the server holds too many requests. Fixed, client-safe message. */
class EngineBusyException : Exception(MESSAGE) {
    companion object {
        const val MESSAGE = "Server busy"
    }
}

/** One generation ran longer than allowed and was stopped. Fixed, client-safe message. */
class GenerationTimeoutException : Exception(MESSAGE) {
    companion object {
        const val MESSAGE = "Generation timed out"
    }
}

/** No engine is loaded, so there is nothing to generate with. Fixed, client-safe message. */
class ModelNotLoadedException : IllegalStateException(MESSAGE) {
    companion object {
        const val MESSAGE = "Model not loaded"
    }
}

/** An embedding text is longer than the model accepts. Fixed, client-safe message; never a silent cut. */
class EmbeddingInputTooLongException(cause: Throwable? = null) : Exception(MESSAGE, cause) {
    companion object {
        const val MESSAGE = "Input too long"
    }
}

/** The engine could not decode an image or audio item (not an image, not audio it reads). Fixed, client-safe message. */
class EmbeddingMediaUndecodableException(cause: Throwable? = null) : Exception(MESSAGE, cause) {
    companion object {
        const val MESSAGE = "Input could not be decoded"
    }
}
