package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * AEAC-72's rules for the Courier page, read from the sources as the repo's other guard tests do: the scanned text is parsed and
 * dropped (never a field, never logged, never saved in instance state), the service is asked with no extras, and the page adds no
 * permission and no second scanner.
 */
class CourierPageSourceTest {
    private val main = File("src/main/java/com/aanand/edgeaicore")
    private val page = File(main, "CourierPage.kt").readText()
    private val pairer = File(main, "CourierPairer.kt").readText()

    @Test
    fun theScannedTextIsReadOnceAndNeverKept() {
        assertEquals("rawValue is read in one place", 1, Regex("rawValue").findAll(pairer).count() + Regex("rawValue").findAll(page).count())
        assertTrue(pairer.contains("onScanned(barcode.rawValue)"))
        // the text is a parameter of onScanned only: no field, no log line and no saved state names it
        assertFalse(Regex("""(var|val)\s+\w*(scanned|rawText|barcodeText)\w*""", RegexOption.IGNORE_CASE).containsMatchIn(page))
        assertFalse(page.contains("onSaveInstanceState"))
        assertFalse(pairer.contains("onSaveInstanceState"))
        assertFalse(File(main, "CourierKeeper.kt").readText().contains("onSaveInstanceState"))
        val activity = File(main, "MainActivity.kt").readText()
        val saved = activity.substringAfter("override fun onSaveInstanceState").substringBefore("    /**")
        // only the page that is open is saved (a flag), nothing of a pairing
        assertFalse(saved.contains("pendingBundle") || saved.contains("summary") || saved.contains("fingerprint"))
        for (line in (page.lines() + pairer.lines()).filter { it.contains("Log.") }) {
            assertFalse(line, line.contains("text") || line.contains("rawValue") || line.contains("bundle"))
        }
    }

    @Test
    fun theFileHookThatStandsInForTheScannerIsInertInReleaseBuilds() {
        val hook = page.substringAfter("fun debugScanFromFile").substringBefore("/** The page was left")
        assertTrue(hook.indexOf("FLAG_DEBUGGABLE") in 0 until hook.indexOf("pairer.debugScan"))
        assertTrue(pairer.substringAfter("fun debugScan").contains("file.delete()"))
    }

    @Test
    fun theServiceIsAskedByTheActionAloneWithNoExtra() {
        val body = pairer.substringAfter("fun applyCourierService").substringBefore("class CourierPairer")
        assertTrue(body.contains("InferenceService.ACTION_APPLY_COURIER"))
        assertFalse(body.contains("putExtra"))
    }

    @Test
    fun theOnlyScannerIsGoogleCodeScannerForQrCodesAlone() {
        assertTrue(pairer.contains("GmsBarcodeScanning"))
        assertTrue(pairer.contains("setBarcodeFormats(Barcode.FORMAT_QR_CODE)"))
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("com.google.android.gms:play-services-code-scanner:16.1.0"))
        assertFalse(gradle.contains("zxing"))
        assertFalse(File("src/main/AndroidManifest.xml").readText().contains("CAMERA"))
    }

    @Test
    fun keystoreAndFileWorkNeverRunsOnTheMainThread() {
        // every keeper call is inside an executor task of the pairer; the page holds no keeper and reads no file itself
        assertFalse(Regex("CourierKeeper\\(").containsMatchIn(page))
        assertFalse(page.contains("readText"))
        for (call in listOf("keeper.decide(", "keeper.replace(", "keeper.forget(")) {
            val before = pairer.substring(0, pairer.indexOf(call).also { assertTrue(call, it > 0) })
            assertTrue(call, before.lastIndexOf("io.execute") > before.lastIndexOf("    fun "))
        }
        // the first pairing's save is a helper that only the io task of onScanned calls
        assertTrue(pairer.contains("is PairDecision.SaveNew -> saveNew("))
    }

    @Test
    fun theScannerIsMadeFromTheActivityForTheCallAloneAndLeavingEndsAScanThatNeverReported() {
        val scan = pairer.substringAfter("fun scan(launcher: Context)").substringBefore("/** What the scanner read")
        assertTrue(scan.contains("GmsBarcodeScanning.getClient(launcher, options)"))
        // no field keeps the launcher, and the listeners capture nothing of it
        assertFalse(pairer.contains("launcher ="))
        assertFalse(Regex("(val|var) \\w*launcher", RegexOption.IGNORE_CASE).containsMatchIn(pairer))
        assertTrue(pairer.substringAfter("fun leave()").substringBefore("}").contains("scanning = false"))
        // ending a hold puts the in-memory status back to Off at once
        assertTrue(pairer.contains("resetStatus = { CourierStatusStore.publish(CourierStatusSnapshot.OFF) }"))
        // replacing with nothing pending changes nothing
        assertTrue(pairer.substringAfter("fun replace()").contains("CourierVisit.pendingBundle ?: return"))
    }

    @Test
    fun theVisitOutlivesTheActivityAndHoldsNoActivity() {
        assertTrue(pairer.contains("object CourierVisit"))
        assertTrue(pairer.contains("WeakReference"))
        assertFalse(pairer.contains("Activity"))
        assertTrue(pairer.contains("context.applicationContext"))
    }

    @Test
    fun theDependencyIsDocumentedWithItsReason() {
        val docs = File("../docs/standards/dependencies.md").readText()
        assertTrue(docs.contains("play-services-code-scanner:16.1.0"))
        assertTrue(docs.contains("Google Play services"))
        assertTrue(docs.contains("no camera permission"))
    }

    @Test
    fun theKeysAreSealedByTheLibrarysKeystoreStore() {
        assertTrue(File(main, "CourierAndroid.kt").readText().contains("AndroidSourceKeyStore.create(context)"))
        assertTrue(pairer.contains("AndroidCourierKeys.store(app)"))
    }
}
