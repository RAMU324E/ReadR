package io.legado.app.help.http

import io.legado.app.lib.cronet.NewCallBack
import io.legado.app.model.analyzeRule.toHexResponse
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.chromium.net.UrlRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

class RequestLifecycleTest {
    private val request = Request.Builder().url("https://reader.example.org").build()

    private class FakeRequest(val onStart: () -> Unit = {}) : UrlRequest() {
        var started = false
        var canceled = false
        override fun start() {
            started = true
            onStart()
        }
        override fun cancel() { canceled = true }
        override fun isDone() = canceled
        override fun followRedirect() = Unit
        override fun read(buffer: ByteBuffer) = Unit
        override fun getStatus(listener: StatusListener) = Unit
    }

    @Test
    fun responseTimeoutCancelsLatestHopAndPreventsFurtherRedirects() {
        val client = OkHttpClient.Builder().callTimeout(25, TimeUnit.MILLISECONDS).build()
        val callback = NewCallBack(request, client.newCall(request), 1000)
        val latest = FakeRequest()
        val initial = FakeRequest { callback.startRequest(latest) }
        assertThrows(IOException::class.java) { callback.waitForDone(initial) }
        assertTrue(latest.started)
        assertTrue(latest.canceled)
        assertFalse(initial.canceled)
        val next = FakeRequest()
        assertThrows(IOException::class.java) { callback.startRequest(next) }
        assertFalse(next.started)
    }

    @Test
    fun canceledCallCannotStartTheRedirectedRequest() {
        val call = OkHttpClient().newCall(request)
        val callback = NewCallBack(request, call, 1000)
        callback.startRequest(FakeRequest())
        call.cancel()
        val next = FakeRequest()
        assertThrows(IOException::class.java) { callback.startRequest(next) }
        assertFalse(next.started)
    }

    private fun response(code: Int, onClose: () -> Unit): Response {
        val source = object : ForwardingSource(Buffer().writeUtf8("body")) {
            override fun close() {
                onClose()
                super.close()
            }
        }
        return Response.Builder().request(request).code(code).message("test")
            .protocol(Protocol.HTTP_1_1).body(source.buffer().asResponseBody()).build()
    }

    @Test
    fun typedResponsePreservesFinalUrlAndErrorStatusAndClosesTheBody() {
        var closed = false
        val finalUrl = "https://other.example.net/forbidden"
        val raw = response(403) { closed = true }.newBuilder()
            .request(request.newBuilder().url(finalUrl).build()).build()
        val result = raw.toHexResponse()
        assertEquals("626f6479", result.body)
        assertEquals(403, result.code())
        assertEquals(finalUrl, result.url)
        assertTrue(closed)
    }

    @Test
    fun retryClosesOnlyIntermediateFailuresBeforeStartingNextAttempt() = runBlocking {
        val events = mutableListOf<String>()
        var attempt = 0
        val client = OkHttpClient.Builder().addInterceptor {
            val id = ++attempt
            events.add("start$id")
            response(503) { events.add("close$id") }
        }.build()
        val final = client.newCallResponse(retry = 1) { url(request.url) }
        assertEquals(listOf("start1", "close1", "start2"), events)
        final.close()
        assertEquals("close2", events.last())
    }

    @Test
    fun undeliveredResponseClosesBeforeAndAfterContinuationResume() = runBlocking {
        for (cancelFirst in listOf(true, false)) {
            lateinit var callback: Callback
            val call = object : Call by OkHttpClient().newCall(request) {
                override fun enqueue(responseCallback: Callback) { callback = responseCallback }
            }
            var closed = false
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { call.await() }
            if (cancelFirst) waiting.cancel()
            callback.onResponse(call, response(200) { closed = true })
            waiting.cancel()
            waiting.join()
            assertTrue(closed)
        }
    }
}
