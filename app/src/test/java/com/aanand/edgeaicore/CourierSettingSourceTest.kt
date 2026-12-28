package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `docs/standards/security.md`: the Courier setting lives in the app's own prefs, is off by default, is read by the service
 * and written only by the app's screens, and never comes from an intent (the service is exported in debug builds). The checks
 * read the sources, as the repo's other guard tests do.
 */
class CourierSettingSourceTest {
    private val main = File("src/main/java/com/aanand/edgeaicore")
    private val debug = File("src/debug/java/com/aanand/edgeaicore/debug")
    private fun sources(dir: File) = dir.walkTopDown().filter { it.extension == "kt" }.toList()

    @Test
    fun theSettingIsOffByDefaultInItsOwnPrefs() {
        val text = File(main, "CourierSetting.kt").readText()
        assertTrue(text.contains("getBoolean(KEY_ON, false)"))
        assertTrue(text.contains("PREFS_NAME = \"edge_ai_core_courier\""))
    }

    @Test
    fun noIntentExtraCarriesCourier() {
        val extras = Regex("""(get|put)\w*Extra\(""")
        val offenders = (sources(main) + sources(debug)).filter { file ->
            file.readLines().any { extras.containsMatchIn(it) && it.contains("courier", ignoreCase = true) }
        }
        assertEquals(emptyList<File>(), offenders)
        // the debug hook takes no extra at all
        assertFalse(File(debug, "CourierDebugActivity.kt").readText().let { extras.containsMatchIn(it) })
    }

    @Test
    fun theServiceReadsTheSettingAndOnlyEverSwitchesItOff() {
        val service = File(main, "InferenceService.kt").readText()
        assertTrue(service.contains("CourierSetting.get(this)"))
        assertFalse(service.contains("CourierSetting.set("))
        assertTrue(service.contains("CourierSetting.switchOffFromService(this)"))
        val setting = File(main, "CourierSetting.kt").readText()
        val off = setting.substringAfter("fun switchOffFromService").substringBefore("/**")
        assertTrue(off.contains("putBoolean(KEY_ON, false)"))
        assertFalse(off.contains("true"))
    }

    @Test
    fun onlyTheCourierPageAndTheDebugHookWriteTheSetting() {
        val writers = (sources(main) + sources(debug)).filter { it.readText().contains("CourierSetting.set(") }.map { it.name }
        assertEquals(setOf("CourierPage.kt", "CourierPairer.kt", "CourierDebugActivity.kt"), writers.toSet())
        // the service never writes it, and the page writes it from the person's own presses only
        assertFalse(File(main, "InferenceService.kt").readText().contains("CourierSetting.set("))
    }

    @Test
    fun theForwarderNeverFollowsARedirectOrUsesAProxy() {
        val text = File(main, "CourierForwarder.kt").readText()
        for (needle in listOf("followRedirects(false)", "followSslRedirects(false)", "proxy(Proxy.NO_PROXY)")) assertTrue(needle, text.contains(needle))
    }

    @Test
    fun courierStopsBeforeTheServerOnStopAndOnDestroy() {
        val service = File(main, "InferenceService.kt").readText()
        assertTrue(Regex("""courier\.shutdown\(\)\s*stopServer\(\)""").containsMatchIn(service))
        assertTrue(Regex("""if \(courierMade\) courier\.shutdown\(\)\s*if \(serverMade\) stopServer\(\)""").containsMatchIn(service))
    }

    @Test
    fun theApplyActionCarriesNoValue() {
        val service = File(main, "InferenceService.kt").readText()
        val body = service.substringAfter("private fun onApplyCourier").substringBefore("/** Re-checks")
        assertFalse(body.contains("intent"))
    }

    @Test
    fun theLinkLogsNoSecretsOrContent() {
        val logging = Regex("""Log\.\w\(.*""")
        for (name in listOf("CourierLink.kt", "CourierAndroid.kt", "CourierForwarder.kt", "CourierRosterStore.kt")) {
            for (line in File(main, name).readLines().filter { logging.containsMatchIn(it) }) {
                assertFalse("$name logs more than a state or a code: $line", Regex("token|body|secret|record|keys\\b|bundle|prompt|content", RegexOption.IGNORE_CASE).containsMatchIn(line.replace("keys_unreadable", "")))
            }
        }
    }
}
