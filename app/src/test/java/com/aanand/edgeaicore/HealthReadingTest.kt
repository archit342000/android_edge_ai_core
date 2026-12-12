package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HealthReadingTest {
    private val withBackend = StringResources.get(STRINGS, "log_health")
    private val statusOnly = StringResources.get(STRINGS, "log_health_status")

    private fun line(body: String) = HealthReading.logLine(body, withBackend, statusOnly)

    @Test
    fun theServersAnswerReadsAsItsStatusAndBackend() {
        assertEquals("Health check: ok, on CPU", line("""{ "backend": "CPU", "status": "ok" }"""))
        assertEquals(HealthReading("ok", "GPU"), HealthReading.parse("""{"status":"ok","backend":"GPU"}"""))
    }

    @Test
    fun withoutABackendOnlyTheStatusIsShown() {
        assertEquals("Health check: ok", line("""{"status":"ok","backend":null}"""))
        assertEquals("Health check: ok", line("""{"status":"ok"}"""))
        assertEquals("Health check: ok", line("""{"status":"ok","backend":3}"""))
    }

    @Test
    fun anAnswerThatCannotBeReadIsShownAsItCame() {
        for (body in listOf("not json at all", "[1, 2]", """{"backend":"CPU"}""", """{"status":5}""", "", "\"ok\"")) {
            assertNull(body, HealthReading.parse(body))
            assertEquals("Health check: $body", line(body))
        }
    }

    companion object {
        private const val STRINGS = "strings_tests.xml"
    }
}
