package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test

class TestRequestFailedTest {
    @Test
    fun theMessageCarriesTheCodeAndTheServersFixedError() {
        val e = TestRequestFailed(404, "model_not_found")
        assertEquals(404, e.code)
        assertEquals("HTTP 404: model_not_found", e.message)
    }
}
