package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/**
 * The words of the Tests and logs fold and the microphone, in the hand-off’s English (Console at Rest `docs/apps/edge.md`):
 * read from the string resources and formatted as the app formats them, so numbers take a comma (Part 9).
 */
class TestsWordsTest {
    private fun tests(name: String, vararg args: Any) = format(StringResources.get("strings_tests.xml", name), args)

    private fun format(template: String, args: Array<out Any>) = String.format(Locale.US, template, *args)

    /** A line that counts the tokens tried, for a size other than 1 (`other`). */
    private fun tried(name: String, vararg args: Any) = format(StringResources.plural("strings_tests.xml", name, "other"), args)

    @Test
    fun theProbesLogLinesAreTheHandOffs() {
        assertEquals(
            "Tried 8,192 tokens: loaded in 4.2 s on GPU. Memory 2,140 MB, 1,310 MB of it the model. The model is back as it was.",
            tried("log_probe_loaded", 8192, 4.2, "GPU", 2140, 1310),
        )
        assertEquals(
            "Tried 10,000 tokens: this model stops at 4,096, so 4,096 was used. Loaded in 1.5 s on CPU. " +
                "Memory 1,024 MB, 300 MB of it the model. The model is back as it was.",
            tried("log_probe_clamped", 10_000, 4096, 1.5, "CPU", 1024, 300),
        )
        assertEquals("Tried 8,192 tokens: the model didn’t load. The model is back as it was.", tried("log_probe_failed", 8192))
        assertEquals("Tried 8,192 tokens: loading took too long. The model is back as it was.", tried("log_probe_timeout", 8192))
        assertEquals(
            "Tried 131,072 tokens: the model didn’t load and couldn’t be put back. Start the server again.",
            tried("log_probe_not_restored", 131_072),
        )
        assertEquals("Can’t try a size while a request or a model load is running.", tests("log_probe_busy"))
        assertEquals("Can’t try a size: no model is running.", tests("log_probe_no_model"))
        assertEquals(
            "Tried 8,192 tokens: the app was stopped while loading. The size may be too large for this phone.",
            tried("log_probe_killed", 8192),
        )
    }

    @Test
    fun aSizeOfOneTokenIsSaidInTheSingular() {
        for (name in listOf("log_probe_loaded", "log_probe_clamped", "log_probe_failed", "log_probe_timeout", "log_probe_not_restored", "log_probe_killed")) {
            val one = StringResources.plural("strings_tests.xml", name, "one")
            val other = StringResources.plural("strings_tests.xml", name, "other")
            assertEquals(name, other.replaceFirst("tokens", "token"), one)
        }
        assertEquals("Tried 1 token: loading took too long. The model is back as it was.",
            format(StringResources.plural("strings_tests.xml", "log_probe_timeout", "one"), arrayOf(1)))
    }

    @Test
    fun tryingASizeIsWordedAsDrawn() {
        assertEquals("Context size to try", tests("probe_label"))
        assertEquals("8192", tests("probe_example"))
        assertEquals("Try this size", tests("probe_button"))
        assertEquals("Loads the model at this size, measures it, then puts it back as it was.", tests("probe_help"))
        assertEquals("Enter a whole number above 0.", tests("probe_size_invalid"))
        assertEquals("Couldn’t try that size. Try again.", tests("probe_start_failed"))
        assertEquals("Trying 8,192 tokens…", format(StringResources.plural("strings_server.xml", "status_trying_size", "other"), arrayOf(8192)))
        assertEquals("Trying 1 token…", format(StringResources.plural("strings_server.xml", "status_trying_size", "one"), arrayOf(1)))
    }

    @Test
    fun busyButtonsSayWhatTheyAreDoing() {
        assertEquals("Running…", tests("busy_running"))
        assertEquals("Recording…", tests("busy_recording"))
        assertEquals("Trying…", tests("busy_trying"))
    }

    @Test
    fun eachOffReasonSaysWhy() {
        assertEquals("Start the server to run these.", StringResources.get("strings.xml", "reason_start_server_first"))
        assertEquals("Wait for the size to be tried.", StringResources.get("strings.xml", "reason_wait_for_probe"))
        assertEquals("Wait for the test to finish.", StringResources.get("strings.xml", "reason_wait_for_test"))
    }

    @Test
    fun theMicrophoneCardAndNoticeAreWordedAsDrawn() {
        assertEquals("Use the microphone for the audio test?", tests("explain_microphone_title"))
        assertEquals(
            "The test records 5 s of sound and sends it to the server on this phone. Nothing leaves the device.",
            tests("explain_microphone_body"),
        )
        assertEquals("Allow microphone", tests("explain_microphone_allow"))
        assertEquals(
            "The microphone is off for this app. Turn it on in system settings to run the audio test.",
            tests("microphone_off"),
        )
        assertEquals("Open settings", tests("open_settings"))
        assertEquals("Nothing logged yet.", tests("log_empty"))
    }

    @Test
    fun theServerLinesThatNameTheProbeUseItsNewName() {
        assertEquals("Couldn’t reach the server. Try again.", StringResources.get("strings_server.xml", "service_unreachable"))
        assertEquals(
            "The model couldn’t load. Try another backend or model, or a smaller context size. Tests and logs can try a size for you.",
            StringResources.get("strings_service.xml", "status_load_failed"),
        )
        assertEquals(
            "The app was stopped while trying a context size. Start the server again; if it happens again, use a smaller context size.",
            StringResources.get("strings_service.xml", "status_probe_killed"),
        )
    }
}
