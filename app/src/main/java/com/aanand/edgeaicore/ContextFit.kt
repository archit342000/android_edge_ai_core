package com.aanand.edgeaicore

/** How a requested context size relates to what the loaded model declares. */
enum class ContextFit {
    /** No size was requested: the engine uses the model's default. */
    MODEL_DEFAULT,

    /** The size is within the declared maximum (or equal to it). */
    WITHIN,

    /** The size is above the declared maximum of a fixed-context model, so the load clamps it. */
    CLAMPED,

    /** The size is above the declared maximum of a dynamic-context model, which keeps it. */
    ABOVE_DYNAMIC,

    /** A size was requested for a model that declares no maximum, so nothing can be checked. */
    UNDECLARED
}
