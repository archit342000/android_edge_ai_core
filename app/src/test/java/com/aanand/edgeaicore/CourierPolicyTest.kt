package com.aanand.edgeaicore

import com.aanand.edgeaicore.CourierPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class CourierPolicyTest {
    private fun next(
        setting: Boolean = true, keys: Boolean = true, listener: Boolean = true, model: Boolean = true,
        running: Boolean = false, person: Boolean = false, held: Boolean = false,
    ) = CourierPolicy.next(setting, keys, listener, model, running, person, held)

    @Test
    fun startsOnlyWhenTheSettingIsOnKeysExistTheListenerIsUpAndAModelIsReady() {
        assertEquals(Action.START, next())
        assertEquals(Action.STOP, next(setting = false))
        assertEquals(Action.STOP, next(keys = false))
        assertEquals(Action.STOP, next(listener = false))
        assertEquals(Action.STOP, next(model = false))
    }

    @Test
    fun aRunningLinkStopsWhenAnyConditionGoes() {
        assertEquals(Action.KEEP, next(running = true))
        assertEquals(Action.STOP, next(running = true, setting = false))
        assertEquals(Action.STOP, next(running = true, keys = false))
        assertEquals(Action.STOP, next(running = true, listener = false))
        assertEquals(Action.STOP, next(running = true, model = false))
    }

    @Test
    fun onlyThePersonRestartsARunningLink() {
        assertEquals(Action.KEEP, next(running = true, person = false))
        assertEquals(Action.RESTART, next(running = true, person = true))
        assertEquals(Action.START, next(running = false, person = true))
    }

    @Test
    fun aHoldBeatsEverythingEvenAPersonAndTheSwitch() {
        assertEquals(Action.STOP, next(held = true))
        assertEquals(Action.STOP, next(held = true, person = true))
        assertEquals(Action.STOP, next(held = true, running = true))
    }

    @Test
    fun idleStatusWaitsForTheServerOnlyWhenOnAndPaired() {
        assertEquals(CourierStatusSnapshot.WAITING_FOR_SERVER, CourierPolicy.idleStatus(setting = true, hasKeys = true))
        assertEquals(CourierStatusSnapshot.OFF, CourierPolicy.idleStatus(setting = true, hasKeys = false))
        assertEquals(CourierStatusSnapshot.OFF, CourierPolicy.idleStatus(setting = false, hasKeys = true))
    }
}
