package com.aanand.edgeaicore

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.util.Locale

/**
 * The server's answer to `/v1/health` (`HealthResponse`) as the Tests and logs fold shows it: "ok, on CPU" rather than the raw
 * JSON. Plain Kotlin; the words come in as templates from the string resources.
 */
data class HealthReading(val status: String, val backend: String?) {
    companion object {
        private const val STATUS = "status"
        private const val BACKEND = "backend"

        /** The reading in [body], or null when it is not a JSON object with a string `status`. */
        fun parse(body: String): HealthReading? {
            val root = try {
                JsonParser.parseString(body)
            } catch (e: JsonParseException) {
                return null
            }
            if (!root.isJsonObject) return null
            val obj = root.asJsonObject
            val status = obj.get(STATUS)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
            val backend = obj.get(BACKEND)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            return HealthReading(status, backend)
        }

        /**
         * The log line for [body]: the status and backend through [withBackend] (two `%s`), the status alone through [statusOnly]
         * (one `%s`) when no backend is named, and the body as it came through [statusOnly] when it cannot be read.
         */
        fun logLine(body: String, withBackend: String, statusOnly: String): String {
            val reading = parse(body) ?: return String.format(Locale.ROOT, statusOnly, body)
            return if (reading.backend != null) String.format(Locale.ROOT, withBackend, reading.status, reading.backend)
            else String.format(Locale.ROOT, statusOnly, reading.status)
        }
    }
}
