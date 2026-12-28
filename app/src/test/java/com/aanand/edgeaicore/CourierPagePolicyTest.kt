package com.aanand.edgeaicore

import dev.architanand.courier.SourceCounters
import dev.architanand.courier.SourceState
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every state of the Courier page, every reason the switch is off and every line, against the drawings (hand-off screens courier-*). */
class CourierPagePolicyTest {
    private val counters = SourceCounters(requestsServed = 128)

    private fun snap(state: SourceState) = CourierStatusSnapshot.of(state, counters)

    private fun paired(
        status: CourierStatusSnapshot = CourierStatusSnapshot.OFF,
        setting: Boolean = false,
        server: ServerStatus = ServerStatus.READY,
        modelAdded: Boolean = true,
        hasNetwork: Boolean = true,
        comparing: Boolean = false,
        refusal: ScanRefusal? = null,
        batteryMissing: Boolean = false,
        batteryAnswered: Boolean = false,
        batteryAwaiting: Boolean = false,
        lastConnectedMs: Long? = null,
        hasToken: Boolean = true,
    ) = CourierPageState(
        paired = true, setting = setting, status = status, server = server, modelAdded = modelAdded, hasNetwork = hasNetwork,
        batteryMissing = batteryMissing, batteryAnswered = batteryAnswered, batteryAwaiting = batteryAwaiting,
        refusal = refusal, comparing = comparing, nowMs = 100_000, lastConnectedMs = lastConnectedMs, hasToken = hasToken,
    )

    private fun look(s: CourierPageState) = CourierPagePolicy.look(s)

    // ---- not paired

    @Test
    fun notPairedShowsTheMainButtonAndASwitchOffForGoodWithItsReason() {
        val l = look(CourierPageState(paired = false, setting = false, status = CourierStatusSnapshot.OFF, server = ServerStatus.READY, modelAdded = true))
        assertFalse(l.paired)
        assertNull(l.state)
        assertTrue(l.pairShown)
        assertFalse(l.pairBusy)
        assertFalse(l.keysShown)
        assertFalse(l.switchEnabled)
        assertFalse(l.switchChecked)
        assertEquals(CourierLine.SWITCH_PAIR_FIRST, l.switchLine)
        assertEquals(CourierRowLine.NOT_PAIRED, l.rowLine)
        assertTrue(l.facts.isEmpty())
    }

    @Test
    fun openingTheScannerMakesPairBusy() {
        val l = look(CourierPageState(paired = false, setting = false, status = CourierStatusSnapshot.OFF, server = ServerStatus.OFF, modelAdded = false, scanning = true))
        assertTrue(l.pairBusy)
    }

    @Test
    fun aRefusedScanIsARedNoticeWithItsOneAction() {
        fun notice(r: ScanRefusal) = look(CourierPageState(paired = false, setting = false, status = CourierStatusSnapshot.OFF, server = ServerStatus.OFF, modelAdded = false, refusal = r)).scanNotice
        assertEquals(CourierNotice(CourierNoticeText.NOT_A_COURIER_CODE, CourierNoticeKind.BAD, CourierAction.SCAN_AGAIN), notice(ScanRefusal.NOT_A_COURIER_CODE))
        assertEquals(CourierNotice(CourierNoticeText.SCANNER_UNAVAILABLE, CourierNoticeKind.BAD, CourierAction.TRY_AGAIN), notice(ScanRefusal.SCANNER_UNAVAILABLE))
        // another setup has no action: the way out is the Forget row
        assertEquals(CourierNotice(CourierNoticeText.OTHER_SETUP, CourierNoticeKind.BAD, action = null), notice(ScanRefusal.OTHER_SETUP))
    }

    // ---- paired and off

    @Test
    fun pairedAndOffWithAReadyServerCanBeSwitchedOn() {
        val l = look(paired())
        assertEquals(CourierState.OFF, l.state)
        assertEquals(CourierLight.OFF, l.light)
        assertTrue(l.switchEnabled)
        assertFalse(l.switchChecked)
        assertEquals(CourierLine.SWITCH_OFFLINE, l.switchLine)
        assertTrue(l.keysShown)
        assertFalse(l.pairShown)
        assertNull(l.stateNotice)
        assertEquals(CourierRowLine.OFF, l.rowLine)
    }

    @Test
    fun theSwitchIsOffWithItsReasonUntilTheServerCanAnswer() {
        fun l(server: ServerStatus, added: Boolean) = look(paired(server = server, modelAdded = added))
        // no model on the Models tab: that reason first
        assertEquals(CourierLine.SWITCH_ADD_MODEL, l(ServerStatus.OFF, false).switchLine)
        assertEquals(CourierLine.SWITCH_ADD_MODEL, l(ServerStatus.READY, false).switchLine)
        // server off, or failed
        assertEquals(CourierLine.SWITCH_START_SERVER, l(ServerStatus.OFF, true).switchLine)
        assertEquals(CourierLine.SWITCH_START_SERVER, l(ServerStatus.ERROR, true).switchLine)
        // up and every model still loading
        assertEquals(CourierLine.SWITCH_WAIT_MODEL, l(ServerStatus.STARTING, true).switchLine)
        for ((server, added) in listOf(ServerStatus.OFF to false, ServerStatus.OFF to true, ServerStatus.STARTING to true, ServerStatus.ERROR to true)) {
            assertFalse(l(server, added).switchEnabled)
            assertFalse(l(server, added).switchChecked)
        }
        assertTrue(l(ServerStatus.READY, true).switchEnabled)
    }

    // ---- on

    @Test
    fun connectingShowsTheWorkingLightAndAStillPressableSwitch() {
        val l = look(paired(snap(SourceState.Connecting), setting = true))
        assertEquals(CourierState.CONNECTING, l.state)
        assertEquals(CourierLight.WORKING, l.light)
        assertTrue(l.switchChecked)
        assertTrue(l.switchEnabled)
        assertEquals(CourierLine.SWITCH_CONNECTING, l.switchLine)
        assertTrue(l.facts.isEmpty())
        assertEquals(CourierRowLine.CONNECTING, l.rowLine)
    }

    @Test
    fun connectedShowsSinceTheTwoFactsAndHowToClose() {
        val l = look(paired(snap(SourceState.Connected(50_000)), setting = true))
        assertEquals(CourierState.CONNECTED, l.state)
        assertEquals(CourierLight.OK, l.light)
        assertEquals(CourierAside.Since(50_000), l.aside)
        assertEquals(listOf(CourierFact.REQUESTS_SERVED, CourierFact.MODELS_OFFERED), l.facts)
        assertEquals(CourierLine.SWITCH_ONLINE, l.switchLine)
        assertTrue(l.switchChecked)
        assertTrue(l.switchEnabled)
        assertNull(l.stateNotice)
        assertEquals(CourierRowLine.CONNECTED, l.rowLine)
    }

    @Test
    fun waitingToRetryHasAnAmberLightTheNextTryAndOneNoticeWithTryNow() {
        val status = snap(SourceState.Waiting(retryAt = 124_000, reason = "socket_failed"))
        val noNet = look(paired(status, setting = true, hasNetwork = false, lastConnectedMs = 40_000))
        assertEquals(CourierState.WAITING_TO_RETRY, noNet.state)
        assertEquals(CourierLight.WARN, noNet.light)
        assertEquals(CourierAside.NextTry(24), noNet.aside)
        assertEquals(CourierNotice(CourierNoticeText.NO_NETWORK, CourierNoticeKind.WARN, CourierAction.TRY_NOW), noNet.stateNotice)
        assertEquals(listOf(CourierFact.LAST_CONNECTED, CourierFact.REQUESTS_SERVED), noNet.facts)
        assertEquals(CourierLine.SWITCH_ONLINE, noNet.switchLine)
        assertTrue(noNet.switchChecked)
        assertEquals(CourierRowLine.WAITING_NO_NETWORK, noNet.rowLine)

        val online = look(paired(status, setting = true, hasNetwork = true))
        assertEquals(CourierNotice(CourierNoticeText.UNREACHABLE, CourierNoticeKind.WARN, CourierAction.TRY_NOW), online.stateNotice)
        // never connected in this process: no Last connected fact
        assertEquals(listOf(CourierFact.REQUESTS_SERVED), online.facts)
        assertEquals(CourierRowLine.WAITING, online.rowLine)
    }

    @Test
    fun theNextTryIsNeverBelowOneSecond() {
        assertEquals(24L, CourierPagePolicy.secondsUntil(124_000, 100_000))
        assertEquals(25L, CourierPagePolicy.secondsUntil(124_001, 100_000))
        assertEquals(1L, CourierPagePolicy.secondsUntil(100_000, 100_000))
        assertEquals(1L, CourierPagePolicy.secondsUntil(90_000, 100_000))
    }

    @Test
    fun waitingForTheServerHasNoNoticeNoActionAndAnOnSwitch() {
        val l = look(paired(CourierStatusSnapshot.WAITING_FOR_SERVER, setting = true, server = ServerStatus.OFF))
        assertEquals(CourierState.WAITING_FOR_SERVER, l.state)
        assertEquals(CourierLight.WARN, l.light)
        assertEquals(CourierAside.None, l.aside)
        assertNull(l.stateNotice)
        assertTrue(l.switchChecked)
        assertTrue(l.switchEnabled)
        assertEquals(CourierLine.SWITCH_WAITING_SERVER, l.switchLine)
        assertEquals(CourierRowLine.WAITING_FOR_SERVER, l.rowLine)
    }

    @Test
    fun onAndPairedWithTheLinkNotYetUpReadsAsWaitingForTheServer() {
        // the service has not said anything yet (it is not running): Courier is on and waits
        assertEquals(CourierState.WAITING_FOR_SERVER, look(paired(CourierStatusSnapshot.OFF, setting = true, server = ServerStatus.OFF)).state)
    }

    @Test
    fun aStatusLeftOverFromBeforeSwitchingOffReadsAsOff() {
        val l = look(paired(snap(SourceState.Connected(5)), setting = false))
        assertEquals(CourierState.OFF, l.state)
        assertFalse(l.switchChecked)
    }

    // ---- no access token (AEAC-74)

    private val noToken = CourierNotice(CourierNoticeText.NO_TOKEN, CourierNoticeKind.BAD, action = null)

    @Test
    fun connectedWithNoTokenSaysRequestsAreRefusedAndIsNotGreen() {
        val l = look(paired(snap(SourceState.Connected(1)), setting = true, hasToken = false))
        assertEquals(noToken, l.stateNotice)
        assertEquals(CourierLight.BAD, l.light)
        assertTrue(l.switchChecked)
        assertTrue(l.switchEnabled)
    }

    @Test
    fun theOtherOnStatesWithNoNoticeOfTheirOwnSayItToo() {
        for (status in listOf(snap(SourceState.Connecting), CourierStatusSnapshot.WAITING_FOR_SERVER)) {
            assertEquals(noToken, look(paired(status, setting = true, hasToken = false)).stateNotice)
        }
    }

    @Test
    fun aTokenThatExistsAgainBringsBackThePlainConnected() {
        val l = look(paired(snap(SourceState.Connected(1)), setting = true, hasToken = true))
        assertNull(l.stateNotice)
        assertEquals(CourierLight.OK, l.light)
    }

    @Test
    fun withCourierOffOrHeldOrUnreachableTheMissingTokenIsNotSaid() {
        // switching on makes a token, so Off needs no words; a final or waiting state keeps its own notice and action
        assertNull(look(paired(setting = false, hasToken = false)).stateNotice)
        assertEquals(CourierNoticeText.REMOVED, look(paired(snap(SourceState.Removed), hasToken = false)).stateNotice?.text)
        val waiting = look(paired(snap(SourceState.Waiting(retryAt = 124_000, reason = "socket_failed")), setting = true, hasToken = false))
        assertEquals(CourierNoticeText.UNREACHABLE, waiting.stateNotice?.text)
    }

    // ---- final states

    @Test
    fun removedAndRefusedShowTheSwitchOffAndDisabledWithTheirReasonAndPairAgain() {
        val removed = look(paired(snap(SourceState.Removed), setting = true))
        assertEquals(CourierState.REMOVED, removed.state)
        assertEquals(CourierLight.BAD, removed.light)
        assertFalse(removed.switchChecked)
        assertFalse(removed.switchEnabled)
        assertEquals(CourierLine.SWITCH_REMOVED, removed.switchLine)
        assertEquals(CourierNotice(CourierNoticeText.REMOVED, CourierNoticeKind.BAD, CourierAction.PAIR_AGAIN), removed.stateNotice)
        assertTrue(removed.keysShown)
        assertEquals(CourierRowLine.REMOVED, removed.rowLine)

        val refused = look(paired(snap(SourceState.Refused("access_denied")), setting = true))
        assertEquals(CourierState.REFUSED, refused.state)
        assertFalse(refused.switchEnabled)
        assertEquals(CourierLine.SWITCH_REFUSED, refused.switchLine)
        assertEquals(CourierNotice(CourierNoticeText.REFUSED, CourierNoticeKind.BAD, CourierAction.PAIR_AGAIN), refused.stateNotice)
        assertEquals(CourierRowLine.REFUSED, refused.rowLine)
    }

    @Test
    fun keysThatCannotBeOpenedAreNotARefusalAndHaveTheirOwnWord() {
        val l = look(paired(CourierStatusSnapshot.keysUnreadable(), setting = true))
        assertEquals(CourierState.KEYS_UNREADABLE, l.state)
        assertEquals(CourierLight.BAD, l.light)
        assertEquals(CourierRowLine.KEYS_UNREADABLE, l.rowLine)
        assertFalse(l.switchEnabled)
        assertEquals(CourierLine.SWITCH_KEYS_UNREADABLE, l.switchLine)
        assertEquals(CourierNotice(CourierNoticeText.KEYS_UNREADABLE, CourierNoticeKind.BAD, CourierAction.PAIR_AGAIN), l.stateNotice)
        // a refusal by the gateway is a different state with a different word
        assertEquals(CourierState.REFUSED, look(paired(snap(SourceState.Refused("access_denied")), setting = false)).state)
    }

    @Test
    fun aHeldFinalStateShowsWhateverTheSettingIsAndTheSwitchIsReallyOff() {
        // the service switched the setting off when it held the state: the switch is off because it is off, and cannot be pressed
        for (status in listOf(snap(SourceState.Removed), snap(SourceState.Refused("access_denied")), CourierStatusSnapshot.keysUnreadable())) {
            val l = look(paired(status, setting = false))
            assertTrue(l.state in setOf(CourierState.REMOVED, CourierState.REFUSED, CourierState.KEYS_UNREADABLE))
            assertFalse(l.switchChecked)
            assertFalse(l.switchEnabled)
            assertTrue(l.keysShown)
        }
    }

    @Test
    fun onceTheHoldIsEndedThePageIsOffAndTheSwitchWaitsForThePerson() {
        val l = look(paired(CourierStatusSnapshot.OFF, setting = false))
        assertEquals(CourierState.OFF, l.state)
        assertTrue(l.switchEnabled)
        assertFalse(l.switchChecked)
    }

    // ---- notices of this visit

    @Test
    fun justAfterAPairingTheFingerprintIsToBeComparedAndTheStateLineWaits() {
        val l = look(paired(comparing = true))
        assertNull(l.state)
        assertEquals(CourierNotice(CourierNoticeText.COMPARE, CourierNoticeKind.INFO, CourierAction.FORGET_THESE_KEYS), l.scanNotice)
        assertTrue(l.keysShown)
        assertTrue(l.switchEnabled)
        assertEquals(CourierLine.SWITCH_OFFLINE, l.switchLine)
    }

    @Test
    fun theStateLineIsHiddenOnlyWhileComparingKeysThatAreStillOff() {
        assertNull(look(paired(comparing = true)).state)
    }

    @Test
    fun theStateLineShowsInEveryOtherStateEvenWhileComparing() {
        // Archit's trial: switched on before the laptop answered, the page waits and says so (courier-waiting) with the reminder above
        val waiting = look(paired(snap(SourceState.Waiting(retryAt = 124_000, reason = "socket_failed")), setting = true, comparing = true))
        assertEquals(CourierState.WAITING_TO_RETRY, waiting.state)
        assertEquals(CourierAside.NextTry(24), waiting.aside)
        assertNotNull(waiting.scanNotice)
        assertNotNull(waiting.stateNotice)
        for (status in listOf(snap(SourceState.Connecting), snap(SourceState.Connected(1)), CourierStatusSnapshot.WAITING_FOR_SERVER)) {
            assertNotNull(look(paired(status, setting = true, comparing = true)).state)
        }
    }

    @Test
    fun theReminderEndsAtTheFirstConnectedAndNotBefore() {
        assertTrue(CourierPagePolicy.reminderStillDue(comparing = true, state = CourierState.OFF))
        assertFalse(CourierPagePolicy.reminderStillDue(comparing = true, state = CourierState.CONNECTED))
        assertFalse(CourierPagePolicy.reminderStillDue(comparing = false, state = CourierState.OFF))
    }

    @Test
    fun switchingOnAndTryNowDoNotEndTheReminder() {
        // switch-on gives Connecting or Waiting; Try now gives Connecting again: none of them is Connected
        for (state in listOf(CourierState.CONNECTING, CourierState.WAITING_TO_RETRY, CourierState.WAITING_FOR_SERVER, CourierState.OFF)) {
            assertTrue(state.name, CourierPagePolicy.reminderStillDue(comparing = true, state = state))
        }
    }

    @Test
    fun leavingThePageAndForgettingEndTheReminder() {
        CourierVisit.comparing = true
        CourierVisit.leave()
        assertFalse(CourierVisit.comparing)
        // forgetting sets it false in CourierPairer.forget (CourierPageSourceTest)
        val forget = java.io.File("src/main/java/com/aanand/edgeaicore/CourierPairer.kt").readText().substringAfter("fun forget()").substringBefore("fun debugScan")
        assertTrue(forget.contains("CourierVisit.comparing = false"))
    }

    @Test
    fun aCodeForAnotherSetupKeepsTheKeysAndSaysSo() {
        val l = look(paired(refusal = ScanRefusal.OTHER_SETUP))
        assertEquals(CourierState.OFF, l.state)
        assertEquals(CourierNotice(CourierNoticeText.OTHER_SETUP, CourierNoticeKind.BAD, action = null), l.scanNotice)
        assertTrue(l.keysShown)
    }

    // ---- the battery card

    @Test
    fun theBatteryCardShowsOnlyWhileCourierIsOnAndTheExemptionIsMissingAndNotAnswered() {
        val connected = snap(SourceState.Connected(1))
        assertTrue(look(paired(connected, setting = true, batteryMissing = true)).batteryCard)
        assertFalse(look(paired(connected, setting = true, batteryMissing = false)).batteryCard)
        assertFalse(look(paired(connected, setting = true, batteryMissing = true, batteryAnswered = true)).batteryCard)
        // off, removed and refused do not ask
        assertFalse(look(paired(setting = false, batteryMissing = true)).batteryCard)
        assertFalse(look(paired(snap(SourceState.Removed), setting = true, batteryMissing = true)).batteryCard)
        // waiting for the server is on
        assertTrue(look(paired(CourierStatusSnapshot.WAITING_FOR_SERVER, setting = true, batteryMissing = true)).batteryCard)
    }

    @Test
    fun theBatteryCardsButtonsAreOffWhileItsRequestWaits() {
        val l = look(paired(snap(SourceState.Connected(1)), setting = true, batteryMissing = true, batteryAwaiting = true))
        assertTrue(l.batteryCard)
        assertFalse(l.batteryButtons)
    }

    // ---- the row and the words

    @Test
    fun theRowSaysTheSameAsThePage() {
        val s = paired(snap(SourceState.Connected(1)), setting = true)
        assertEquals(look(s).rowLine, CourierPagePolicy.rowLine(s))
        assertEquals(CourierRowLine.NOT_PAIRED, CourierPagePolicy.rowLine(s.copy(paired = false)))
    }

    @Test
    fun modelsOfferedCountsTheKindsThatAreReady() {
        assertEquals(CourierPagePolicy.Offered(2, CourierPagePolicy.OfferedKinds.CHAT_AND_EMBEDDING), CourierPagePolicy.offered(1, 1))
        assertEquals(CourierPagePolicy.Offered(3, CourierPagePolicy.OfferedKinds.CHAT), CourierPagePolicy.offered(3, 0))
        assertEquals(CourierPagePolicy.Offered(1, CourierPagePolicy.OfferedKinds.EMBEDDING), CourierPagePolicy.offered(0, 1))
        assertEquals(CourierPagePolicy.Offered(0, CourierPagePolicy.OfferedKinds.NONE), CourierPagePolicy.offered(0, 0))
    }

    @Test
    fun theLightsLevelsAreThoseOfTheStatusLightDrawable() {
        assertEquals(listOf(0, 1, 2, 3, 4), listOf(CourierLight.OFF, CourierLight.WORKING, CourierLight.OK, CourierLight.BAD, CourierLight.WARN).map { it.level })
    }

    @Test
    fun timesFollowPart9() {
        val zone = ZoneId.of("UTC")
        // 2026-12-13 14:02 UTC is a Sunday
        val now = java.time.ZonedDateTime.of(2026, 12, 13, 18, 0, 0, 0, zone).toInstant().toEpochMilli()
        fun at(y: Int, m: Int, d: Int, h: Int = 14, min: Int = 2) =
            java.time.ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("14:02", CourierClock.format(at(2026, 12, 13), now, zone))
        assertEquals("Wed", CourierClock.format(at(2026, 12, 9), now, zone))
        assertEquals("3 Nov", CourierClock.format(at(2026, 11, 3), now, zone))
        assertEquals("3 Nov 2025", CourierClock.format(at(2025, 11, 3), now, zone))
    }
}
