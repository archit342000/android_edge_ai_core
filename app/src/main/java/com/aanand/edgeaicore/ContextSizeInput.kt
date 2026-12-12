package com.aanand.edgeaicore

import java.util.Locale

/** Reads the context size box: empty means the model's default, otherwise a whole number above 0. */
object ContextSizeInput {
    sealed interface Result

    /** Empty: use the model's own context size. */
    data object ModelDefault : Result

    /** A context size in tokens. */
    data class Tokens(val count: Int) : Result

    /** Anything else; the box shows the reason and nothing is saved or started. */
    data object Invalid : Result

    fun parse(text: String): Result {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ModelDefault
        val n = trimmed.toIntOrNull() ?: return Invalid
        return if (n > 0) Tokens(n) else Invalid
    }

    /** The value the service and the saved setting use: 0 for the model's default. */
    fun toStored(result: Result): Int? = when (result) {
        ModelDefault -> 0
        is Tokens -> result.count
        Invalid -> null
    }

    /** A note about a [typed] value that the running model does not take as it is, against the maximum it [declared]. */
    data class Note(val fit: ContextFit, val modelId: String, val declared: Int, val typed: Int)

    /**
     * The note for what is typed in the box, against the running model's [reading]: only for a value above the model's
     * declared maximum (clamped for a fixed-context model, kept for a dynamic one). No note for an empty or invalid box,
     * a value within the maximum, a model with no declared maximum, or when no model runs.
     */
    fun noteFor(text: String, reading: ContextReading?): Note? {
        if (reading == null) return null
        val typed = (parse(text) as? Tokens)?.count ?: return null
        val declared = reading.declared ?: return null
        val fit = reading.fitFor(typed)
        return if (fit == ContextFit.CLAMPED || fit == ContextFit.ABOVE_DYNAMIC) Note(fit, reading.modelId, declared, typed) else null
    }

    /** A number as the app's words write it, with commas between the thousands ("131,072"). */
    fun grouped(n: Int): String = String.format(Locale.ROOT, "%,d", n)
}
