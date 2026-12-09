package com.aanand.edgeaicore

import android.util.Log
import kotlinx.coroutines.CancellationException

/**
 * Runs one probe for the service: checks the claim and the refusal rules, calls the engine probe and files the outcome in
 * [ContextProbeStore] under its own token. Plain Kotlin; the service passes its functions in.
 *
 * @param probe the engine probe for a size
 * @param status the server status now
 * @param loading true while a start is loading a model
 */
class ContextProbeRunner(
    private val probe: suspend (Int) -> ContextProbeResult,
    private val status: () -> ServerStatus,
    private val loading: () -> Boolean
) {
    /**
     * Runs the probe claimed with [token] for [requested] tokens. Does nothing when [token] is not the current claim (a
     * foreign or stale intent). A stop (cancellation) frees the slot without a result and is rethrown. Returns the result
     * it filed, or null when it filed none.
     */
    suspend fun run(token: Long, requested: Int): ContextProbeResult? {
        if (!ContextProbeStore.owns(token)) return null
        val refusal = ContextProbeStore.refusalFor(status(), loading())
        if (refusal != null) {
            return ContextProbeResult.refused(requested, refusal).also { ContextProbeStore.finish(token, it) }
        }
        try {
            return probe(requested).also { ContextProbeStore.finish(token, it) }
        } catch (e: CancellationException) {
            ContextProbeStore.abandon(token)
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Context probe failed", e)
            return ContextProbeResult.failed(requested).also { ContextProbeStore.finish(token, it) }
        } finally {
            // Whatever ended the run (an Error included), the slot is not left claimed; a no-op once finished.
            ContextProbeStore.abandon(token)
        }
    }

    companion object {
        private const val TAG = "ContextProbeRunner"
    }
}
