package com.aanand.edgeaicore

/** A test request the server answered with an HTTP error: [code] and the server's own fixed error [body]. */
class TestRequestFailed(val code: Int, body: String) : Exception("HTTP $code: $body")
