package com.aanand.edgeaicore

import dev.architanand.courier.SourceBundle
import dev.architanand.courier.SourceKeyStore
import dev.architanand.courier.SourceKeys
import dev.architanand.courier.StateException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Saving, replacing and forgetting the keys, with the setting and the service on fakes (AEAC-72). */
class CourierKeeperTest {
    private class FakeStore : SourceKeyStore {
        var record: ByteArray? = null
        var deleted = 0
        var failDelete = false
        var failSave = false
        var unreadable = false

        override fun load(): ByteArray? {
            if (unreadable) throw StateException("cannot be opened")
            return record
        }

        override fun save(record: ByteArray) {
            if (failSave) throw IOException("disk full")
            this.record = record
        }

        override fun delete() {
            deleted++
            if (failDelete) throw IOException("busy")
            record = null
        }
    }

    private val events = mutableListOf<String>()
    private val store = FakeStore()
    private var setting = true
    private var serviceReachable = true
    private val keeper = CourierKeeper(store, { setting = it; events += "setting=$it" }, { events += "apply"; serviceReachable }, nowMs = { 1_000L })

    private fun bundle(text: String = CourierTestBundles.text()) = SourceBundle.parse(text)

    @Test
    fun aFirstPairingSavesTheKeysSwitchesCourierOffAndAsksTheServiceToApply() {
        keeper.saveNew(bundle())
        val saved = (keeper.stored() as StoredKeys.Present).keys
        assertEquals("phone", saved.sourceId)
        assertEquals(bundle().fingerprint, saved.fingerprint)
        assertFalse(setting)
        assertEquals(listOf("setting=false", "apply"), events)
    }

    @Test
    fun aFailedSaveLeavesTheSettingAndTheServiceAlone() {
        store.failSave = true
        try {
            keeper.saveNew(bundle())
            fail("expected an IOException")
        } catch (e: IOException) {
            // the page says so
        }
        assertTrue(setting)
        assertTrue(events.isEmpty())
        assertNull(store.record)
    }

    @Test
    fun decideReadsTheSavedKeysForTheRules() {
        assertTrue(keeper.decide(CourierTestBundles.text()) is PairDecision.SaveNew)
        keeper.saveNew(bundle())
        assertTrue(keeper.decide(CourierTestBundles.text(hpke = 5)) is PairDecision.AskReplace)
        assertEquals(PairDecision.OtherSetup, keeper.decide(CourierTestBundles.text(root = 99)))
        assertEquals(PairDecision.NotACourierCode, keeper.decide("nonsense"))
    }

    @Test
    fun keysThatCannotBeOpenedAreReplacedByAnyGoodCode() {
        keeper.saveNew(bundle())
        store.unreadable = true
        assertEquals(StoredKeys.Unreadable, keeper.stored())
        // another root is not "another setup" when nothing can be compared: the person is pairing again
        assertTrue(keeper.decide(CourierTestBundles.text(root = 99)) is PairDecision.SaveNew)
    }

    @Test
    fun aRecordThatIsNotOursIsUnreadableNotACrash() {
        store.record = "not a record".toByteArray()
        assertEquals(StoredKeys.Unreadable, keeper.stored())
    }

    @Test
    fun nothingSavedIsNone() {
        assertEquals(StoredKeys.None, keeper.stored())
    }

    @Test
    fun aReEnrolmentReplacesTheKeysAndTurnsCourierOffUntilItIsSwitchedOnAgain() {
        keeper.saveNew(bundle())
        events.clear()
        setting = true
        val newer = bundle(CourierTestBundles.text(hpke = 20, heartbeat = 30))
        keeper.replace(newer)
        val keys = (keeper.stored() as StoredKeys.Present).keys
        assertEquals(newer.fingerprint, keys.fingerprint)
        assertFalse(setting)
        assertEquals(listOf("setting=false", "apply"), events)
    }

    @Test
    fun replacingWithNothingSavedIsRefused() {
        try {
            keeper.replace(bundle())
            fail("expected an IOException")
        } catch (e: IOException) {
            // nothing to replace
        }
        assertTrue(events.isEmpty())
    }

    @Test
    fun forgettingTurnsTheSettingOffDeletesTheStoreAndThenAsksTheServiceToApply() {
        keeper.saveNew(bundle())
        events.clear()
        setting = true
        keeper.forget()
        assertNull(store.record)
        assertEquals(1, store.deleted)
        assertFalse(setting)
        // the setting is off before the service looks, and the service is asked last
        assertEquals(listOf("setting=false", "apply"), events)
        assertEquals(StoredKeys.None, keeper.stored())
    }

    @Test
    fun forgettingSaysWhetherTheServiceWasToldToStop() {
        keeper.saveNew(bundle())
        assertTrue(keeper.forget())
        keeper.saveNew(bundle())
        serviceReachable = false
        // the keys are gone and the setting is off, but a running link was not told: the page must not claim more
        assertFalse(keeper.forget())
        assertNull(store.record)
    }

    @Test
    fun forgettingStillStopsTheLinkWhenTheStoreCannotBeDeleted() {
        keeper.saveNew(bundle())
        events.clear()
        store.failDelete = true
        try {
            keeper.forget()
            fail("expected an IOException")
        } catch (e: IOException) {
            // the page says the keys are still there
        }
        assertFalse(setting)
        assertEquals(listOf("setting=false", "apply"), events)
    }

    @Test
    fun theSavedRecordCarriesNoScannedTextAndTheKeysShowNone() {
        val text = CourierTestBundles.text(clientSecret = "another-made-up-secret")
        keeper.saveNew(bundle(text))
        assertFalse(String(store.record!!, Charsets.UTF_8).contains("courier-source:"))
        assertFalse(SourceKeys.decode(store.record!!).toString().contains("another-made-up-secret"))
    }
}
