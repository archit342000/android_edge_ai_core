package com.aanand.edgeaicore

/** The one rule for a requested context size against the model's declared maximum. */
object ContextLimit {
    /**
     * The size the engine is given. A null [requested] stays null (the engine then uses its own default). A fixed-context
     * model ([dynamic] false) with a [declared] maximum above 0 gets at most that maximum; a dynamic one keeps the request.
     */
    fun effective(requested: Int?, declared: Int, dynamic: Boolean): Int? =
        if (requested != null && declared > 0 && !dynamic && requested > declared) declared else requested

    /** How [requested] relates to [declared] (0 = the model declares none) for a model that is [dynamic] or not. */
    fun fit(requested: Int?, declared: Int, dynamic: Boolean): ContextFit = when {
        requested == null -> ContextFit.MODEL_DEFAULT
        declared <= 0 -> ContextFit.UNDECLARED
        requested <= declared -> ContextFit.WITHIN
        dynamic -> ContextFit.ABOVE_DYNAMIC
        else -> ContextFit.CLAMPED
    }
}
