package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerBindPolicyTest {
    @Test
    fun noListenerStarts() {
        assertEquals(BindAction.START, ServerBindPolicy.next(null, false))
        assertEquals(BindAction.START, ServerBindPolicy.next(null, true))
    }

    @Test
    fun sameModeDoesNothing() {
        assertEquals(BindAction.NONE, ServerBindPolicy.next(false, false))
        assertEquals(BindAction.NONE, ServerBindPolicy.next(true, true))
    }

    @Test
    fun otherModeRestarts() {
        assertEquals(BindAction.RESTART, ServerBindPolicy.next(false, true))
        assertEquals(BindAction.RESTART, ServerBindPolicy.next(true, false))
    }
}
