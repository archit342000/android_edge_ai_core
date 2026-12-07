package com.aanand.edgeaicore

/** The kind of state the server is in. The order matches the levels of `res/drawable/status_light.xml`. */
enum class ServerStatus { OFF, STARTING, READY, ERROR }

/**
 * A server status: its [kind], which decides what the UI allows, a [detail] line shown to the person and, with a ready
 * server, the [context] of the running model.
 */
data class ServerStatusSnapshot(val kind: ServerStatus, val detail: String, val context: ContextReading? = null) {
    companion object {
        val OFF = ServerStatusSnapshot(ServerStatus.OFF, "")
    }
}
