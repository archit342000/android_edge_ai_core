package com.aanand.edgeaicore

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.util.Locale

/**
 * The server's answer to `/v1/load` (`LoadResponse`) as the Tests and logs fold shows it: "0 (gemma-4-e4b 0, embeddinggemma-2-740m 0)".
 * Plain Kotlin; the words come in as templates from the string resources.
 */
data class LoadReading(val load: Int, val models: Map<String, Int>) {
    companion object {
        private const val LOAD = "load"
        private const val MODELS = "models"

        /** The reading in [body], or null when it is not a JSON object with an integer `load`. A missing or odd `models` reads as empty. */
        fun parse(body: String): LoadReading? {
            val root = try {
                JsonParser.parseString(body)
            } catch (e: JsonParseException) {
                return null
            }
            if (!root.isJsonObject) return null
            val obj = root.asJsonObject
            val load = obj.get(LOAD)?.asIntOrNull() ?: return null
            val models = LinkedHashMap<String, Int>()
            obj.get(MODELS)?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (id, count) ->
                count.asIntOrNull()?.let { models[id] = it }
            }
            return LoadReading(load, models)
        }

        private fun com.google.gson.JsonElement.asIntOrNull(): Int? =
            takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asBigDecimal?.let { runCatching { it.intValueExact() }.getOrNull() }

        /**
         * The log line for [body]: the total and the per-model counts through [withModels] (`%1$,d` the total, `%2$s` the list "id 0, id 0"),
         * the total alone through [totalOnly] (`%1$,d`) when no model is named, and the body as it came through [unreadable] (`%1$s`).
         */
        fun logLine(body: String, withModels: String, totalOnly: String, unreadable: String): String {
            val reading = parse(body) ?: return String.format(Locale.ROOT, unreadable, body)
            if (reading.models.isEmpty()) return String.format(Locale.ROOT, totalOnly, reading.load)
            val list = reading.models.entries.joinToString(", ") { "${it.key} ${it.value}" }
            return String.format(Locale.ROOT, withModels, reading.load, list)
        }
    }
}
