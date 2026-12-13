package com.aanand.edgeaicore

import dev.architanand.courier.SourceBundle
import dev.architanand.courier.SourceKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a scanned code means (AEAC-72): the refusals, the re-enrolment and the fingerprint, on made-up bundles. */
class CourierPairingTest {
    private val first = CourierTestBundles.text()
    private fun keys(text: String) = SourceKeys.from(SourceBundle.parse(text))

    @Test
    fun withNothingPairedAGoodCodeIsSaved() {
        val d = CourierPairing.decide(first, null)
        assertTrue(d is PairDecision.SaveNew)
        assertEquals("phone", (d as PairDecision.SaveNew).bundle.sourceId)
    }

    @Test
    fun thingsThatAreNotACourierSourceCodeAreRefused() {
        val refused = listOf(
            "",
            "   ",
            "hello",
            "courier-device:1:eyJ2IjoxfQ",
            "courier-source:2:" + first.removePrefix("courier-source:1:"),
            "courier-source:1:",
            "courier-source:1:!!not base64!!",
            "courier-source:1:" + "A".repeat(5000),
            // a damaged code: the last characters cut off
            first.dropLast(12),
        )
        for (text in refused) {
            assertEquals("for [${text.take(30)}]", PairDecision.NotACourierCode, CourierPairing.decide(text, null))
            assertEquals(PairDecision.NotACourierCode, CourierPairing.decide(text, keys(first)))
        }
    }

    @Test
    fun aCodeForAnotherRootKeyChangesNothing() {
        assertEquals(PairDecision.OtherSetup, CourierPairing.decide(CourierTestBundles.text(root = 50), keys(first)))
    }

    @Test
    fun aCodeForAnotherSourceIdOrHostnameChangesNothingEvenWithTheSameRoot() {
        assertEquals(PairDecision.OtherSetup, CourierPairing.decide(CourierTestBundles.text(sourceId = "tablet"), keys(first)))
        assertEquals(PairDecision.OtherSetup, CourierPairing.decide(CourierTestBundles.text(hostname = "courier-tablet.architanand.dev"), keys(first)))
    }

    @Test
    fun theSameSourceAndRootWithNewKeysIsAReEnrolmentThatAsksFirst() {
        val d = CourierPairing.decide(CourierTestBundles.text(hpke = 20, heartbeat = 30), keys(first))
        assertTrue(d is PairDecision.AskReplace)
        // the very same code again is a re-enrolment too (the keys are the same, nothing is lost by asking)
        assertTrue(CourierPairing.decide(first, keys(first)) is PairDecision.AskReplace)
    }

    @Test
    fun theRootKeyIsReadFromTheRecordAndDiffersPerRoot() {
        val a = CourierPairing.rootKeyOf(keys(first))
        val b = CourierPairing.rootKeyOf(keys(CourierTestBundles.text(root = 9)))
        assertNotNull(a)
        assertNotNull(b)
        assertNotEquals(a, b)
        assertEquals(a, CourierPairing.rootKeyOf(keys(CourierTestBundles.text(hpke = 7))))
    }

    @Test
    fun theParsedBundleShowsNoSecretAndNoRefusalEchoesTheText() {
        val secret = "very-secret-client-value"
        val text = CourierTestBundles.text(clientSecret = secret)
        val d = CourierPairing.decide(text, null) as PairDecision.SaveNew
        assertFalse(d.bundle.toString().contains(secret))
        assertFalse(d.bundle.toString().contains("courier-source"))
        // a refusal is a fixed value with no text in it
        assertEquals("NotACourierCode", PairDecision.NotACourierCode.toString())
        assertEquals("OtherSetup", PairDecision.OtherSetup.toString())
    }

    @Test
    fun theFingerprintIsShownAsTheSpecWritesItOnTwoLinesOfFourGroups() {
        val fingerprint = "3fa9-07c2-b1e4-9d50-e6a8-1c7b-42f3-ad09"
        assertEquals(listOf("3fa9-07c2-b1e4-9d50", "e6a8-1c7b-42f3-ad09"), CourierPairing.fingerprintLines(fingerprint))
        // the one the library computes has eight groups of four hex digits
        val real = keys(first).fingerprint
        assertTrue(real, Regex("([0-9a-f]{4}-){7}[0-9a-f]{4}").matches(real))
        assertEquals(2, CourierPairing.fingerprintLines(real).size)
        assertEquals(real, CourierPairing.fingerprintLines(real).joinToString("-"))
    }

    @Test
    fun aClosedScannerIsNotARefusalButAnyOtherFailureIsTheScannerNotOpening() {
        assertNull(CourierPairing.refusalFor(cancelled = true))
        assertEquals(ScanRefusal.SCANNER_UNAVAILABLE, CourierPairing.refusalFor(cancelled = false))
    }
}
