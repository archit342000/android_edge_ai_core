package com.aanand.edgeaicore

/** The one rule for a requested context size against the model's declared maximum. */
object ContextLimit {
    /**
     * The context a dynamic-context model gets when no size is set: its declared maximum is only the size it ships with
     * (Gemma 4 declares 4096). See docs/larger-context.md.
     */
    const val DYNAMIC_DEFAULT = 131072

    /**
     * The size the engine is given. A null [requested] stays null for a fixed-context model (the engine then uses its own
     * default) and becomes [DYNAMIC_DEFAULT] for a dynamic one. A fixed-context model ([dynamic] false) with a [declared]
     * maximum above 0 gets at most that maximum; a dynamic one keeps an explicit request.
     */
    fun effective(requested: Int?, declared: Int, dynamic: Boolean): Int? = when {
        requested == null -> if (dynamic) DYNAMIC_DEFAULT else null
        declared > 0 && !dynamic && requested > declared -> declared
        else -> requested
    }

    /** How [requested] relates to [declared] (0 = the model declares none) for a model that is [dynamic] or not. */
    fun fit(requested: Int?, declared: Int, dynamic: Boolean): ContextFit = when {
        requested == null -> ContextFit.MODEL_DEFAULT
        declared <= 0 -> ContextFit.UNDECLARED
        requested <= declared -> ContextFit.WITHIN
        dynamic -> ContextFit.ABOVE_DYNAMIC
        else -> ContextFit.CLAMPED
    }
}
