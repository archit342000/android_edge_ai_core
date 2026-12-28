package com.aanand.edgeaicore

import dev.architanand.courier.ForwardRequest
import dev.architanand.courier.ForwardResponse
import dev.architanand.courier.Forwarder
import dev.architanand.courier.RouteAllowList
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * Hands the requests that arrive over the Courier link to this app's own server on loopback, as any local client would:
 * `POST /v1/chat/completions`, `POST /v1/embeddings` and `GET /v1/models` only ([RouteAllowList]; the library already
 * answers anything else with a sealed 404, and this refuses it again). The current token is read from [token] on every
 * request (`TokenManager`), put in the `Authorization` header of that one call and never kept, so Replace token takes
 * effect on the next request. When there is no token the request goes without one and the server answers 401, as for any
 * client.
 *
 * Cancelling the request cancels the OkHttp call, which closes the loopback connection; the server sees the client go
 * ([NettyDisconnect]) and stops the generation. Runs on a library worker thread, so it blocks. Nothing here is logged:
 * not the path's body, the token or the answer.
 */
class LoopbackForwarder(
    private val token: () -> String?,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val client: OkHttpClient = defaultClient(),
) : Forwarder {

    @Throws(IOException::class)
    override fun forward(request: ForwardRequest): ForwardResponse {
        if (!RouteAllowList.isAllowed(request.method, request.path)) throw IOException("route not allowed")
        val builder = Request.Builder().url(baseUrl + request.path)
        token()?.let { builder.header("Authorization", "Bearer $it") }
        if (request.method == "GET") {
            builder.get()
        } else {
            builder.post(request.body.toRequestBody(request.contentType.toMediaTypeOrNull()))
        }
        val call = client.newCall(builder.build())
        // runs on the link's thread (or here, when the request is already cancelled): call.cancel() returns at once
        request.cancel.onCancel { call.cancel() }
        val response = call.execute()
        val body = response.body
        return ForwardResponse(response.code, response.header("Content-Type") ?: DEFAULT_CONTENT_TYPE, body.byteStream())
    }

    companion object {
        /** The server's loopback address; "Allow other devices" does not change it. */
        const val DEFAULT_BASE_URL = "http://127.0.0.1:${OpenAIServer.PORT}"
        private const val DEFAULT_CONTENT_TYPE = "application/octet-stream"
        private const val CONNECT_TIMEOUT_SECONDS = 5L

        /** No read or call timeout: a stream can be silent through a long prefill; the library's own request limit stops a call. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            // loopback only: never follow a redirect elsewhere, never go through a proxy
            .followRedirects(false)
            .followSslRedirects(false)
            .proxy(Proxy.NO_PROXY)
            .build()
    }
}
