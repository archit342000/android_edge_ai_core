package com.aanand.edgeaicore

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.util.Locale
import kotlin.math.sqrt

/**
 * One vector from an `/v1/embeddings` answer as the Tests and logs fold reports it: how many numbers, how long it is (1.000 means
 * normalised) and, for the cosine of two vectors, the numbers themselves, which are kept in memory and never written to the log.
 * Plain Kotlin; the words come in as templates from the string resources, as in [HealthReading].
 */
class EmbeddingReading(private val values: FloatArray) {
    /** How many numbers the vector holds. */
    val count: Int get() = values.size

    /** The Euclidean length of the vector. */
    val length: Double get() = sqrt(values.sumOf { it.toDouble() * it })

    /** The cosine of the angle between this vector and [other], or null when they differ in size or either is all zeros. */
    fun cosine(other: EmbeddingReading): Double? {
        if (other.count != count || count == 0) return null
        val dot = values.indices.sumOf { values[it].toDouble() * other.values[it] }
        val norms = length * other.length
        return if (norms == 0.0) null else dot / norms
    }

    /**
     * "Embed text: gemma, 768 numbers, length 1.000, in 31 ms": [template] takes `%1$s` [lead] (the model or the test's name), `%2$,d`
     * the count, `%3$s` the length to 3 places and `%4$,d` the time.
     */
    fun logLine(template: String, lead: String, millis: Long): String =
        String.format(Locale.ROOT, template, lead, count, String.format(Locale.ROOT, "%.3f", length), millis)

    companion object {
        /** The first vector of [body], or null when it is not a float answer with one (a base64 string, an error, or not JSON). */
        fun parse(body: String): EmbeddingReading? {
            val root = try {
                JsonParser.parseString(body)
            } catch (e: JsonParseException) {
                return null
            }
            if (!root.isJsonObject) return null
            val first = root.asJsonObject.get("data")?.takeIf { it.isJsonArray && it.asJsonArray.size() > 0 }?.asJsonArray?.get(0) ?: return null
            if (!first.isJsonObject) return null
            val array = first.asJsonObject.get("embedding")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            val values = FloatArray(array.size())
            for (i in values.indices) {
                val item = array.get(i)
                if (!item.isJsonPrimitive || !item.asJsonPrimitive.isNumber) return null
                values[i] = item.asFloat
            }
            return EmbeddingReading(values)
        }

        /** "Text and image alike: 0.62": [template] takes the cosine to 2 places as `%1$s`. */
        fun alikeLine(template: String, cosine: Double): String = String.format(Locale.ROOT, template, String.format(Locale.ROOT, "%.2f", cosine))
    }
}
