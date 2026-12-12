package com.aanand.edgeaicore

/**
 * What the Server and Backend tabs show about the running model's context, taken from the [LoadedModel] snapshot the engine
 * recorded at load plus the size the person requested.
 *
 * @property modelId the model the figures belong to (the picked file may have changed since)
 * @property declared the maximum context the model file declares, or null when it declares none
 * @property dynamic true when the model's context can go above the declared maximum
 * @property requested the size that was asked for, or null for the engine default
 * @property effective the context the load recorded (the request after any clamp)
 * @property runs what the model runs with (backend, speculative decoding, encoders), or null when not recorded
 */
data class ContextReading(
    val modelId: String,
    val declared: Int?,
    val dynamic: Boolean,
    val requested: Int?,
    val effective: Int?,
    val runs: RunsWith? = null,
) {
    /** How the original request relates to the declared maximum. */
    val fit: ContextFit get() = fitFor(requested)

    /** How [typed] (null for an empty box) would relate to this model's declared maximum. */
    fun fitFor(typed: Int?): ContextFit = ContextLimit.fit(typed, declared ?: 0, dynamic)

    companion object {
        /** The reading for [model] after a load with [requested], or null when no model is loaded. */
        fun from(model: LoadedModel?, requested: Int?, runs: RunsWith? = null): ContextReading? {
            if (model == null) return null
            return ContextReading(
                modelId = model.id,
                declared = LoadedModel.declaredMaxOf(model.capabilities),
                dynamic = model.capabilities.dynamicContext,
                requested = requested,
                effective = model.contextLength,
                runs = runs,
            )
        }
    }
}

/**
 * What a loaded model runs with, as words the Server tab shows: the [backend] ("GPU"), the speculative decoding mode
 * ("adaptive", or null when off) and the [vision] and [audio] encoder backends (null when the model has none).
 */
data class RunsWith(val backend: String, val speculative: String?, val vision: String?, val audio: String?)
