package com.aanand.edgeaicore

/** How a context probe ended. */
enum class ProbeOutcome {
    /** The model loaded at the probed size. */
    LOADED,

    /** The load threw (the size does not fit this backend or memory). */
    FAILED,

    /** The load did not finish within the load timeout. */
    FAILED_TIMEOUT,

    /** Refused: a request or a start holds the engine. */
    REFUSED_BUSY,

    /** Refused: no model is running. */
    REFUSED_NO_MODEL,

    /** The process died during the probe (found on the next restart). */
    KILLED
}
