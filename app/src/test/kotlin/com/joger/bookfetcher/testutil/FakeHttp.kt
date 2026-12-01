package com.joger.bookfetcher.testutil

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.Collections

/**
 * An OkHttpClient that never touches the network: every request is answered by the first matching
 * stub, and an unmatched request fails the test with an AssertionError (an Error, so providers'
 * `catch (e: Exception)` blocks cannot swallow it).
 */
class FakeHttp {
    private class Stub(
        val matches: (HttpUrl) -> Boolean,
        val code: Int,
        val body: ByteArray,
        val contentType: String,
        val headers: Map<String, String>
    )

    private val stubs = mutableListOf<Stub>()
    val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())

    fun on(
        matches: (HttpUrl) -> Boolean,
        body: String = "",
        code: Int = 200,
        contentType: String = "application/json",
        headers: Map<String, String> = emptyMap()
    ) = onBytes(matches, body.toByteArray(), code, contentType, headers)

    fun onBytes(
        matches: (HttpUrl) -> Boolean,
        body: ByteArray,
        code: Int = 200,
        contentType: String = "application/octet-stream",
        headers: Map<String, String> = emptyMap()
    ) {
        stubs += Stub(matches, code, body, contentType, headers)
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val stub = stubs.firstOrNull { it.matches(request.url) }
                ?: throw AssertionError("Unexpected HTTP request in test: ${request.url}")
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(stub.code)
                .message("Fake")
                .body(stub.body.toResponseBody(stub.contentType.toMediaType()))
                .apply { stub.headers.forEach { (name, value) -> header(name, value) } }
                .build()
        }
        .build()
}

fun hostAndPath(host: String, path: String): (HttpUrl) -> Boolean = { it.host == host && it.encodedPath == path }
