package com.aanand.edgeaicore

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.util.Locale

/**
 * The server's answer to `/v1/health` (`HealthResponse`) as the Tests and logs fold shows it: "ok, 2 models ready" rather than
 * the raw JSON. The answer holds the status only (4.0.0: no backend), so the number of ready models comes from the caller.
 * Plain Kotlin; the words come in as templates from the string resources.
 */
data class HealthReading(val status: String) {
    companion object {
        private const val STATUS = "status"

        /** The reading in [body], or null when it is not a JSON object with a string `status`. */
        fun parse(body: String): HealthReading? {
            val root = try {
                JsonParser.parseString(body)
            } catch (e: JsonParseException) {
                return null
            }
            if (!root.isJsonObject) return null
            val status = root.asJsonObject.get(STATUS)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
            return HealthReading(status)
        }

        /**
         * The log line for [body]: the status and [readyModels] through [withModels] (`%1$s` the status, `%2$d` the count, the
         * template already chosen for that count), the status alone through [statusOnly] (one `%s`) when no model count is
         * known (null or 0), and the body as it came through [statusOnly] when it cannot be read.
         */
        fun logLine(body: String, readyModels: Int?, withModels: String, statusOnly: String): String {
            val reading = parse(body) ?: return String.format(Locale.ROOT, statusOnly, body)
            return if (readyModels != null && readyModels > 0) String.format(Locale.ROOT, withModels, reading.status, readyModels)
            else String.format(Locale.ROOT, statusOnly, reading.status)
        }
    }
}
