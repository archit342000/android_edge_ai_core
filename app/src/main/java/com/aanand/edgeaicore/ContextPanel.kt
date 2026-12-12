package com.aanand.edgeaicore

/** What the Server tab shows about the running model's context. */
data class ServerContext(
    val modelId: String,
    val declared: Int?,
    val dynamic: Boolean,
    /** The context the engine received (after any clamp); null for a fixed-context model with no size requested ("model default"). */
    val tokens: Int?,
    val fit: ContextFit,
    /** What the model runs with besides its backend, or null when that was not recorded. */
    val runs: RunsWith? = null,
) {
    /** What "Model allows" says: [declared] is the stated limit when there is one. */
    val allows: Allows get() = when {
        declared == null -> Allows.NONE
        dynamic -> Allows.DYNAMIC
        else -> Allows.FIXED
    }

    /** Which encoders "Also running" names, and (with [RunsWith.speculative]) whether it names speculative decoding. */
    val encoders: Encoders get() = when {
        runs?.vision != null && runs.audio != null -> Encoders.BOTH
        runs?.vision != null -> Encoders.VISION
        runs?.audio != null -> Encoders.AUDIO
        else -> Encoders.NONE
    }
}

/** How the "Model allows" fact reads: no stated limit, a stated limit and more (dynamic), or up to a fixed limit. */
enum class Allows { NONE, DYNAMIC, FIXED }

/** Which encoders the "Also running" fact names. */
enum class Encoders { BOTH, VISION, AUDIO, NONE }

/** Decides which context lines the Server tab shows; the activity only maps the result to strings and visibility. */
object ContextPanel {
    private val MODEL_KEPT = setOf(StatusReason.PORT_IN_USE, StatusReason.RESTARTING_FOR_NETWORK)

    /** The reading the Backend note is checked against: the running model's, only while the server is ready. */
    fun noteReading(snapshot: ServerStatusSnapshot): ContextReading? = snapshot.context.takeIf { snapshot.kind == ServerStatus.READY }

    /**
     * The facts for [snapshot], or null (hidden) unless a reading was published with it and the model is serving or kept:
     * the server is ready, the listener restarts for the network setting, or the port is in use (the model stays loaded).
     */
    fun server(snapshot: ServerStatusSnapshot): ServerContext? {
        val reading = snapshot.context ?: return null
        if (snapshot.kind != ServerStatus.READY && snapshot.reason !in MODEL_KEPT) return null
        return ServerContext(
            modelId = reading.modelId,
            declared = reading.declared,
            dynamic = reading.dynamic,
            // A fixed-context model with no size requested got none, so the recorded figure is not shown as what it runs with;
            // a dynamic one was given the default size, which is.
            tokens = if (reading.requested != null || reading.dynamic) reading.effective else null,
            fit = reading.fit,
            runs = reading.runs,
        )
    }
}
