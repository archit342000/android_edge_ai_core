package com.aanand.edgeaicore

/** What the Server tab shows about the running model's context. */
data class ServerContext(
    val modelId: String,
    val declared: Int?,
    val dynamic: Boolean,
    /** The context the engine received (after any clamp); null for a fixed-context model with no size requested ("model default"). */
    val tokens: Int?,
    val fit: ContextFit
)

/** Decides which context lines the Server tab shows; the activity only maps the result to strings and visibility. */
object ContextPanel {
    /** The reading the Backend note is checked against: the running model's, only while the server is ready. */
    fun noteReading(snapshot: ServerStatusSnapshot): ContextReading? = snapshot.context.takeIf { snapshot.kind == ServerStatus.READY }

    /** The lines for [snapshot], or null (hidden) unless the server is ready and a reading was published with it. */
    fun server(snapshot: ServerStatusSnapshot): ServerContext? {
        val reading = snapshot.context ?: return null
        if (snapshot.kind != ServerStatus.READY) return null
        return ServerContext(
            modelId = reading.modelId,
            declared = reading.declared,
            dynamic = reading.dynamic,
            // A fixed-context model with no size requested got none, so the recorded figure is not shown as what it runs with;
            // a dynamic one was given the default size, which is.
            tokens = if (reading.requested != null || reading.dynamic) reading.effective else null,
            fit = reading.fit
        )
    }
}
