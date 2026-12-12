package com.aanand.edgeaicore

/**
 * What one context probe found.
 *
 * @property requested the size that was probed, in tokens
 * @property effective the size the engine was given after the clamp to a fixed model's maximum; null when the load did not happen
 * @property loadMs how long the probe load took, in milliseconds
 * @property baselinePssKb this process's PSS with no engine loaded, in KB
 * @property pssKb this process's PSS with the probed engine loaded, in KB
 * @property backend the backend the probe load ran on; null when none ran
 * @property restored true when the previous engine state is back (false: no model is loaded now)
 */
data class ContextProbeResult(
    val requested: Int,
    val effective: Int?,
    val outcome: ProbeOutcome,
    val loadMs: Long = 0,
    val baselinePssKb: Int = 0,
    val pssKb: Int = 0,
    val backend: String? = null,
    val restored: Boolean = true
) {
    /** True when the engine was given less than was asked for. */
    val clamped: Boolean get() = effective != null && effective < requested

    val loadSeconds: Double get() = loadMs / 1000.0

    val pssMb: Int get() = pssKb / KB_PER_MB

    /** The memory the loaded engine added, in MB; never negative (the baseline can still hold freed memory). */
    val deltaMb: Int get() = maxOf(0, (pssKb - baselinePssKb) / KB_PER_MB)

    companion object {
        private const val KB_PER_MB = 1024

        fun refused(requested: Int, outcome: ProbeOutcome) = ContextProbeResult(requested, null, outcome)

        /** The probe threw somewhere unexpected: whether the model is back is unknown, so it counts as not restored. */
        fun failed(requested: Int) = ContextProbeResult(requested, null, ProbeOutcome.FAILED, restored = false)

        /** The process was killed during a probe of [requested] tokens; nothing was measured. */
        fun killed(requested: Int) = ContextProbeResult(requested, null, ProbeOutcome.KILLED, restored = false)
    }
}
