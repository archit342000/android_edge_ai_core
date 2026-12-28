package com.aanand.edgeaicore

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** AEAC-74's rules that need a Context at runtime, read from the sources as the repo's other guard tests do. */
class CourierTokenSourceTest {
    private val main = File("src/main/java/com/aanand/edgeaicore")
    private val manager = File(main, "TokenManager.kt").readText()

    @Test
    fun aTokenIsMadeOnlyWhenThereIsNone() {
        val ensure = manager.substringAfter("fun ensureToken()").substringBefore("fun isValidToken")
        assertTrue(ensure.contains("synchronized(dataLock)"))
        assertTrue(ensure.contains("if (tokenMap.isEmpty()) generateToken()"))
    }

    @Test
    fun onlyThePersonsSwitchOnAndAPairingMakeOne() {
        val page = File(main, "CourierPage.kt").readText()
        assertTrue(page.substringAfter("private fun setCourier").substringBefore("applyService()").contains("if (on) TokenManager.getInstance(activity).ensureToken()"))
        assertTrue(File(main, "CourierPairer.kt").readText().contains("ensureToken = { TokenManager.getInstance(app).ensureToken() }"))
        // the service must not: a token deleted while Courier is on would come back at the next start
        assertFalse(File(main, "InferenceService.kt").readText().contains("ensureToken"))
    }

    @Test
    fun noLogLineCarriesAToken() {
        for (line in manager.lines().filter { it.contains("Log.") }) {
            assertFalse(line, Regex("""\$\{?(token|sanitized)\b""").containsMatchIn(line) || line.contains("take("))
        }
    }

    @Test
    fun theTokensTabTakesUpATokenMadeElsewhereBeforeItDecidesAnything() {
        val render = File(main, "MainActivity.kt").readText().substringAfter("override fun render()")
        assertTrue(render.indexOf("tokensTab.sync()") in 0 until render.indexOf("tokensTab.hasToken"))
    }
}
