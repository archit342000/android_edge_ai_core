package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HealthReadingTest {
    private val one = StringResources.plural(STRINGS, "log_health", "one")
    private val other = StringResources.plural(STRINGS, "log_health", "other")
    private val statusOnly = StringResources.get(STRINGS, "log_health_status")

    private fun line(body: String, ready: Int?) =
        HealthReading.logLine(body, ready, if (ready == 1) one else other, statusOnly)

    // 4.0.0 break: the health answer no longer names a backend, so the line shows the models ready instead of "on CPU".
    @Test
    fun theServersAnswerReadsAsItsStatusAndTheModelsReady() {
        assertEquals("Health check: ok, 2 models ready", line("""{ "status": "ok" }""", 2))
        assertEquals("Health check: ok, 1 model ready", line("""{"status":"ok"}""", 1))
        assertEquals(HealthReading("ok"), HealthReading.parse("""{"status":"ok"}"""))
    }

    @Test
    fun anOldAnswerWithABackendIsStillReadByItsStatus() {
        assertEquals(HealthReading("ok"), HealthReading.parse("""{"status":"ok","backend":"GPU"}"""))
        assertEquals("Health check: ok, 2 models ready", line("""{"status":"ok","backend":"GPU"}""", 2))
    }

    @Test
    fun withoutAModelCountOnlyTheStatusIsShown() {
        assertEquals("Health check: ok", line("""{"status":"ok"}""", null))
        assertEquals("Health check: ok", line("""{"status":"ok"}""", 0))
    }

    @Test
    fun anAnswerThatCannotBeReadIsShownAsItCame() {
        for (body in listOf("not json at all", "[1, 2]", """{"backend":"CPU"}""", """{"status":5}""", "", "\"ok\"")) {
            assertNull(body, HealthReading.parse(body))
            assertEquals("Health check: $body", line(body, 2))
        }
    }

    companion object {
        private const val STRINGS = "strings_tests.xml"
    }
}
