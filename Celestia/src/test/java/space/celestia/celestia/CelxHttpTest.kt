// SPDX-License-Identifier: GPL-2.0-or-later
package space.celestia.celestia

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream

class CelxHttpTest {
    private val servers = mutableListOf<HttpServer>()

    @After fun closeServers() = servers.forEach { it.stop(0) }

    private fun server(handler: (HttpExchange) -> Unit): String {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> exchange.use(handler) }
        servers += server
        server.start()
        return "http://127.0.0.1:${server.address.port}"
    }

    private fun start(
        url: String, verb: String = "GET", headers: List<String> = emptyList(),
        body: ByteArray = byteArrayOf(), timeout: Long = 5000, cap: Int = 1024,
        redirects: Int = 5, headerBytes: Int = 65536, fields: Int = 256,
        download: CelxHttp.Download? = null, maxDownload: Int = cap,
    ) = CelxHttp.start(url.encodeToByteArray(), verb.encodeToByteArray(),
        headers.map { it.encodeToByteArray() }.toTypedArray(), body, timeout, cap, redirects, headerBytes, fields,
        download = download, maxDownload = maxDownload)

    private fun await(request: CelxHttp, seconds: Long = 8): CelxHttp.Result {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < deadline) {
            request.take()?.let {
                assertNull(request.take())
                return it
            }
            Thread.sleep(5)
        }
        throw AssertionError("HTTP request did not complete")
    }

    private fun failed(result: CelxHttp.Result) {
        assertEquals(0, result.status)
        assertTrue(result.error.isNotEmpty())
        assertEquals(0, result.body.size)
    }

    private class Sink(val allowWrite: Boolean = true, val allowFinish: Boolean = true) : CelxHttp.Download {
        val data = ByteArrayOutputStream()
        var finishes = 0
        var largestWrite = 0
        override fun write(bytes: ByteArray, count: Int): Boolean {
            largestWrite = maxOf(largestWrite, count)
            data.write(bytes, 0, count)
            return allowWrite
        }
        override fun finish(): Boolean {
            finishes++
            return allowFinish
        }
    }

    @Test fun downloadsStreamWithinASeparateCapAndOnlyFinishSuccessfulResponses() {
        val payload = ByteArray(64037) { (it * 17).toByte() }
        val base = server { exchange ->
            val status = exchange.requestURI.path.drop(1).toInt()
            exchange.responseHeaders.add("X-Example", "value")
            exchange.sendResponseHeaders(status, if (status == 204) -1 else payload.size.toLong())
            if (status != 204) exchange.responseBody.write(payload)
        }
        for (status in listOf(200, 204, 404)) {
            val sink = Sink()
            val response = await(start("$base/$status", download = sink, maxDownload = payload.size))
            assertEquals(status, response.status)
            assertTrue(response.headers.any { it.decodeToString() == "value" })
            assertTrue(response.body.isEmpty() && response.error.isEmpty())
            assertEquals(if (status == 404) 0 else 1, sink.finishes)
            assertArrayEquals(if (status == 200) payload else byteArrayOf(), sink.data.toByteArray())
            assertTrue(sink.largestWrite <= 8192)
        }
        val oversized = Sink()
        failed(await(start("$base/200", download = oversized, maxDownload = payload.size - 1)))
        assertEquals(0, oversized.largestWrite)
        assertEquals(0, oversized.finishes)
        for (sink in listOf(Sink(allowWrite = false), Sink(allowFinish = false))) {
            failed(await(start("$base/200", download = sink, maxDownload = payload.size)))
            assertEquals(if (sink.allowWrite) 1 else 0, sink.finishes)
        }
    }

    @Test fun downloadsNeverFinishTruncatedOrUnboundedOverflowResponses() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            for (framing in listOf("", "Content-Length: 8194\r\n")) {
                val sink = Sink()
                val limit = if (framing.isEmpty()) 8192 else 8194
                val request = start("http://127.0.0.1:${listener.localPort}", download = sink, maxDownload = limit)
                listener.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\n${framing}\r\n".toByteArray())
                    socket.getOutputStream().write(ByteArray(8193))
                }
                failed(await(request))
                assertEquals(0, sink.finishes)
                assertTrue(sink.data.size() in 1..limit)
            }
        }
    }

    @Test fun redirectsPreserveBinaryBodyAndSameOriginHeadersWithoutSavingCookies() {
        val url = server { ex ->
            if (ex.requestURI.path == "/") {
                ex.responseHeaders.add("Location", "/next")
                ex.responseHeaders.add("Set-Cookie", "session=secret; Path=/")
                ex.sendResponseHeaders(307, -1)
            } else {
                val data = ex.requestBody.readBytes()
                ex.responseHeaders.add("X-Observed", ex.requestMethod)
                ex.responseHeaders.add("X-Observed", ex.requestHeaders.getFirst("X-Caller"))
                ex.responseHeaders.add("X-Cookie", ex.requestHeaders.getFirst("Cookie") ?: "none")
                ex.sendResponseHeaders(422, data.size.toLong())
                ex.responseBody.write(data)
            }
        }
        val binary = byteArrayOf(0, -1, 42, -128)
        val result = await(start(url, "PATCH", listOf("X-Caller", "value"), binary))
        assertEquals(422, result.status)
        assertArrayEquals(binary, result.body)
        assertTrue(result.error.isEmpty())
        val fields = result.headers.map { it.decodeToString() }.chunked(2)
        assertEquals(listOf("PATCH", "value"), fields.filter { it[0].equals("X-Observed", true) }.map { it[1] })
        assertTrue(fields.any { it[0].equals("X-Cookie", true) && it[1] == "none" })
    }

    @Test fun unsafeOrUnsupportedRequestsDoNotReachPeer() {
        val hits = AtomicInteger()
        val target = server { ex -> hits.incrementAndGet(); ex.sendResponseHeaders(200, -1) }
        for (location in listOf(target, target.replace("://", "://@"), target.replace("http:", "file:"))) {
            val redirect = server { ex ->
                ex.responseHeaders.add("Location", location)
                ex.sendResponseHeaders(302, -1)
            }

            failed(await(start(redirect, headers = listOf("X-Secret", "private"))))
        }
        failed(await(start(target.replace("://", "://user@"))))
        failed(await(start(target, "GET", body = byteArrayOf(7))))
        failed(await(start(target, "UNKNOWN")))
        for (fields in listOf(listOf("uPgRaDe", "h2c"), listOf("CONNECTION", "keep-alive, UpGrAdE"))) {
            failed(await(start(target, headers = fields)))
        }
        assertEquals(0, hits.get())
    }

    @Test fun numericHostsMustBeCanonicalIpv4BeforeConnectingOrFollowingRedirects() {
        val hits = AtomicInteger()
        val target = server { ex -> hits.incrementAndGet(); ex.sendResponseHeaders(204, -1) }
        fun rejected(url: String) {
            val result = await(start(url))
            failed(result)
            assertEquals("Invalid numeric HTTP host", result.error.decodeToString())
        }
        for (host in listOf("127.1", "192.0.2.1.", "127.00.0.1", "256.0.0.1", "2130706433")) {
            rejected(target.replace("127.0.0.1", host))
        }
        val redirect = server { ex ->
            ex.responseHeaders.add("Location", target.replace("127.0.0.1", "127.0.0.1."))
            ex.sendResponseHeaders(302, -1)
        }
        rejected(redirect)
        assertEquals(0, hits.get())
        assertEquals(204, await(start(target)).status)
        assertEquals(1, hits.get())
    }

    @Test fun redirectsRejectMethodChangesBeforeFollowUpAndPreserve307And308() {
        val followUps = AtomicInteger()
        val metadata = listOf("cOnTeNt-DiGeSt", "Digest", "Repr-Digest", "Content-Location",
            "Content-Language", "Content-Type", "Content-Encoding", "Last-Modified")
        val payload = "payload".encodeToByteArray()
        val url = server { ex ->
            val code = ex.requestURI.path.substringAfterLast('/').toInt()
            if (ex.requestURI.path.startsWith("/start/")) {
                ex.requestBody.readBytes()
                ex.responseHeaders.add("Location", "/next/$code")
                ex.sendResponseHeaders(code, -1)
            } else {
                followUps.incrementAndGet()
                val valid = ex.requestMethod == "POST" && ex.requestBody.readBytes().contentEquals(payload) &&
                    ex.requestHeaders.getFirst("X-Caller") == "keep" &&
                    metadata.all { ex.requestHeaders.getFirst(it) == "metadata" }
                ex.sendResponseHeaders(if (valid) 204 else 400, -1)
            }
        }
        val headers = metadata.flatMap { listOf(it, "metadata") } + listOf("X-Caller", "keep")
        for (code in listOf(301, 302, 303)) {
            for (method in listOf("POST", "PUT")) {
                val result = await(start("$url/start/$code", method, headers, payload))
                failed(result)
                assertEquals("HTTP redirect would change the request method", result.error.decodeToString())
            }
        }
        assertEquals(0, followUps.get())
        for (code in listOf(307, 308)) {
            assertEquals("redirect $code", 204, await(start("$url/start/$code", "POST", headers, payload)).status)
        }
        assertEquals(2, followUps.get())
    }

    @Test fun unsolicitedUpgradeIsRejectedAndConnectionClosed() {
        ServerSocket().use { listener ->
            listener.bind(InetSocketAddress("127.0.0.1", 0))
            listener.soTimeout = 5000
            val request = start("http://127.0.0.1:${listener.localPort}/")
            listener.accept().use { socket ->
                socket.soTimeout = 5000
                val input = socket.getInputStream().bufferedReader()
                while (!input.readLine().isNullOrEmpty()) { }
                socket.getOutputStream().write(
                    "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: fixture\r\n\r\n".toByteArray())
                failed(await(request))
                assertEquals(-1, input.read())
            }
        }
    }

    @Test fun onlyIfCachedReturnsSynthesizedGatewayTimeout() {
        val hits = AtomicInteger()
        val url = server { ex -> hits.incrementAndGet(); ex.sendResponseHeaders(200, -1) }
        val response = await(start(url, headers = listOf("Cache-Control", "only-if-cached")))
        assertEquals(504, response.status)
        assertTrue(response.error.isEmpty())
        assertEquals(0, hits.get())
    }

    @Test fun conditionalGetPreserves304RepresentationHeadersWithoutReadingABody() {
        val tag = "\"v1\""
        val url = server { ex ->
            if (ex.requestMethod == "GET" && ex.requestHeaders.getFirst("If-None-Match") == tag) {
                ex.responseHeaders.add("ETag", tag)
                val length = ex.requestURI.path.drop(1)
                ex.responseHeaders.add("Content-Length", length)
                if (length == "8") ex.responseHeaders.add("Content-Encoding", "gzip")
                ex.sendResponseHeaders(304, -1)
            } else ex.sendResponseHeaders(200, -1)
        }
        for (length in listOf("8", "1048577")) {
            val result = await(start("$url/$length", headers = listOf("If-None-Match", tag), cap = 32))
            assertEquals(304, result.status)
            assertTrue(result.body.isEmpty())
            assertTrue(result.error.isEmpty())
            val fields = result.headers.map { it.decodeToString() }.chunked(2)
            assertTrue(fields.any { it[0].equals("ETag", true) && it[1] == tag })
            assertTrue(fields.any { it[0].equals("Content-Length", true) && it[1] == length })
            if (length == "8") assertTrue(fields.any { it[0].equals("Content-Encoding", true) && it[1] == "gzip" })
        }
        failed(await(start("$url/8", headers = listOf("If-None-Match", tag), fields = 1)))
    }

    @Test fun persistent304IsPublishedWithoutWaitingForTheBodyDiscardTimeout() {
        ServerSocket().use { listener ->
            listener.bind(InetSocketAddress("127.0.0.1", 0))
            listener.soTimeout = 5000
            // Start timing only after connection setup; allow scheduling jitter on individual runs.
            val fastest = (1..4).minOf {
                val request = start("http://127.0.0.1:${listener.localPort}/", headers = listOf("If-None-Match", "\"v1\""))
                listener.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    val before = System.nanoTime()
                    socket.getOutputStream().write("HTTP/1.1 304 Not Modified\r\nContent-Length: 8192\r\n\r\n".toByteArray())
                    val response = await(request)
                    val elapsed = System.nanoTime() - before
                    assertEquals(304, response.status)
                    assertTrue(response.error.isEmpty())
                    assertEquals(-1, reader.read())
                    elapsed
                }
            }
            assertTrue("304 waited ${TimeUnit.NANOSECONDS.toMillis(fastest)} ms", fastest < TimeUnit.MILLISECONDS.toNanos(90))
        }
    }

    @Test fun http1ChunkedBodiesAreDeliveredWhile205IsRejectedAndHeaderOnlyMetadataIsPreserved() {
        ServerSocket().use { listener ->
            listener.bind(InetSocketAddress("127.0.0.1", 0))
            listener.soTimeout = 5000
            fun exchange(status: Int, verb: String = "GET"): CelxHttp.Result {
                val request = start("http://127.0.0.1:${listener.localPort}/", verb)
                listener.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) { }
                    val location = if (status == 302) "Location: /next\r\n" else ""
                    val body = when {
                        verb == "HEAD" || status == 304 -> ""
                        status == 205 -> "0\r\n\r\n"
                        else -> "1\r\na\r\n0\r\n\r\n"
                    }
                    socket.getOutputStream().write(("HTTP/1.1 $status Test\r\nTransfer-Encoding: chunked\r\n" +
                        "$location\r\n$body").toByteArray())
                    if (status == 302) {
                        listener.accept().use { nextSocket ->
                            nextSocket.soTimeout = 5000
                            val nextInput = nextSocket.getInputStream().bufferedReader()
                            while (!nextInput.readLine().isNullOrEmpty()) { }
                            nextSocket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray())
                        }
                    }
                    return await(request, seconds = 2)
                }
            }
            val ok = exchange(200)
            assertEquals(200, ok.status)
            assertEquals("a", ok.body.decodeToString())
            assertTrue(ok.error.isEmpty())
            val redirected = exchange(302)
            assertEquals(200, redirected.status)
            assertEquals("ok", redirected.body.decodeToString())
            assertTrue(redirected.error.isEmpty())
            val reset = exchange(205)
            failed(reset)
            assertEquals("Unsupported HTTP transfer encoding", reset.error.decodeToString())
            for ((status, verb) in listOf(304 to "GET", 200 to "HEAD")) {
                val result = exchange(status, verb)
                assertEquals(status, result.status)
                assertTrue(result.body.isEmpty() && result.error.isEmpty())
                assertTrue(result.headers.map { it.decodeToString() }.chunked(2).any {
                    it[0].equals("Transfer-Encoding", true) && it[1] == "chunked"
                })
            }
        }
    }

    @Test fun readsMayWaitLongerThanOkHttpDefaultWithinCelxTimeout() {
        val url = server { ex ->
            Thread.sleep(10_500)
            ex.sendResponseHeaders(204, -1)
        }
        assertEquals(204, await(start(url, timeout = 15_000), seconds = 18).status)
    }

    @Test fun capsApplyToRedirectsHeadersAndFixedLengthBodies() {
        val hops = AtomicInteger()
        val url = server { ex ->
            ex.responseHeaders.add("X-Duplicate", "a".repeat(80))
            ex.responseHeaders.add("X-Duplicate", "b".repeat(80))
            if (ex.requestURI.path == "/loop") {
                hops.incrementAndGet()
                ex.responseHeaders.add("Location", "/loop")
                ex.sendResponseHeaders(302, -1)
            } else {
                ex.sendResponseHeaders(200, 64)
                ex.responseBody.write(ByteArray(64))
            }
        }
        failed(await(start("$url/loop", redirects = 1)))
        assertEquals(2, hops.get())
        failed(await(start("$url/loop", fields = 1)))
        failed(await(start("$url/loop", headerBytes = 160)))
        assertEquals(4, hops.get())
        val over = await(start(url, cap = 8))
        failed(over)
        assertTrue(over.error.size <= 8)
        assertEquals(64, await(start(url, cap = 64)).body.size)
    }

    @Test fun negotiatesIdentityAndRejectsUnsolicitedSingleOrMultiMemberGzip() {
        val member = ByteArrayOutputStream().apply {
            GZIPOutputStream(this).use { it.write(ByteArray(4096)) }
        }.toByteArray()
        val url = server { ex ->
            val requested = ex.requestHeaders.getFirst("Accept-Encoding")
            val body = when (ex.requestURI.path) {
                "/single" -> member
                "/multi" -> member + member
                else -> requested.toByteArray()
            }
            if (ex.requestURI.path != "/") ex.responseHeaders.add("Content-Encoding", "gzip")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.write(body)
        }
        assertEquals("identity", await(start(url)).body.decodeToString())
        failed(await(start("$url/single")))
        failed(await(start("$url/multi")))
    }

    @Test fun http10ResponsesAreNotReusedOrReplayed() {
        ServerSocket().use { listener ->
            listener.bind(InetSocketAddress("127.0.0.1", 0))
            listener.soTimeout = 3000
            repeat(4) {
                val request = start("http://127.0.0.1:${listener.localPort}/")
                listener.accept().use { socket ->
                    socket.soTimeout = 3000
                    val reader = socket.getInputStream().bufferedReader()
                    assertEquals("GET / HTTP/1.1", reader.readLine())
                    while (!reader.readLine().isNullOrEmpty()) { }
                    socket.getOutputStream().write("HTTP/1.0 200 OK\r\nContent-Length: 1\r\n\r\nx".toByteArray())
                    assertEquals("x", await(request).body.decodeToString())
                    assertEquals(-1, reader.read())
                }
            }
        }
    }

    @Test fun compoundTransferCodingsAreNeverDelivered() {
        ServerSocket().use { listener ->
            listener.bind(InetSocketAddress("127.0.0.1", 0))
            listener.soTimeout = 3000
            for (fields in listOf("Transfer-Encoding: gzip, chunked", "Transfer-Encoding: deflate\r\nTransfer-Encoding: chunked")) {
                val request = start("http://127.0.0.1:${listener.localPort}/")
                listener.accept().use { socket ->
                    socket.soTimeout = 3000
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\n$fields\r\n\r\n1\r\nx\r\n0\r\n\r\n".toByteArray())
                }
                failed(await(request))
            }
        }
    }

    @Test fun conflictingContentLengthsAreRejectedBeforeReadingTheBody() {
        ServerSocket().use { listener ->
            listener.bind(InetSocketAddress("127.0.0.1", 0))
            listener.soTimeout = 3000
            fun exchange(fields: String, payload: String, eof: Boolean = false, verb: String = "GET"): CelxHttp.Result {
                val request = start("http://127.0.0.1:${listener.localPort}/", verb, cap = 32)
                listener.accept().use { socket ->
                    socket.soTimeout = 3000
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\n$fields\r\n\r\n$payload".toByteArray())
                    if (eof) socket.shutdownOutput()
                    return await(request, seconds = 2)
                }
            }
            failed(exchange("Content-Length: 8\r\ncontent-length: 3", "abc"))
            failed(exchange("Content-Length: 8, 3", ""))
            val valid = exchange("Content-Length: 3\r\ncontent-length: 3", "abc")
            assertEquals(200, valid.status)
            assertEquals("abc", valid.body.decodeToString())
            val overflow = "0009223372036854775808"
            failed(exchange("Content-Length: $overflow", "abc", eof = true))
            failed(exchange("Content-Length: 00033, 33", ""))
            failed(exchange("Content-Length: 008, 8", "abc", eof = true))
            failed(exchange("Content-Length: 02, 2", "abc", eof = true))
            val equivalent = exchange("Content-Length: 0003, 3\r\nContent-Length: 003, 03", "abc")
            assertEquals(200, equivalent.status)
            assertEquals("abc", equivalent.body.decodeToString())
            assertEquals(200, exchange("Content-Length: 0, 0", "").status)
            val metadata = exchange("Content-Length: $overflow, 9223372036854775808", "", verb = "HEAD")
            assertEquals(200, metadata.status)
            assertTrue(metadata.body.isEmpty() && metadata.error.isEmpty())
        }
    }

    @Test fun unreadBodiesAreAbortedBeforeClosingFailedOrRedirectedCalls() {
        ServerSocket().use { listener ->
            listener.bind(InetSocketAddress("127.0.0.1", 0))
            listener.soTimeout = 3000
            fun acceptRequest() = listener.accept().apply {
                soTimeout = 3000
                val reader = getInputStream().bufferedReader()
                while (!reader.readLine().isNullOrEmpty()) { }
            }
            for (redirect in listOf(false, true)) {
                val fastest = (1..4).minOf {
                    val request = start("http://localhost:${listener.localPort}/", cap = 2,
                        headers = listOf("Connection", "keep-alive"))
                    val elapsed = acceptRequest().use { socket ->
                        val reply = if (redirect) "302 Found\r\nLocation: /next\r\nContent-Length: 2\r\n\r\n"
                            else "200 OK\r\nConnection: close\r\n\r\nabc"
                        val before = System.nanoTime()
                        socket.getOutputStream().write("HTTP/1.1 $reply".toByteArray())
                        assertEquals(-1, socket.getInputStream().read())
                        System.nanoTime() - before
                    }
                    if (redirect) {
                        acceptRequest().use { socket ->
                            socket.getOutputStream().write("HTTP/1.1 204 No Content\r\n\r\n".toByteArray())
                        }
                        assertEquals(204, await(request).status)
                    } else failed(await(request))
                    elapsed
                }
                assertTrue("redirect=$redirect took ${TimeUnit.NANOSECONDS.toMillis(fastest)} ms",
                    fastest < TimeUnit.MILLISECONDS.toNanos(90))
            }
        }
    }

    @Test fun callerExpectIsRejectedBeforeSendingPost() {
        val hits = AtomicInteger()
        val url = server { ex -> hits.incrementAndGet(); ex.sendResponseHeaders(204, -1) }
        for (value in listOf("100-continue", "custom")) {
            val result = await(start(url, "POST", listOf("eXpEcT", value), "payload".encodeToByteArray()))
            failed(result)
            assertEquals("Caller-supplied Expect is unsupported", result.error.decodeToString())
        }
        assertEquals(0, hits.get())
    }

    @Test fun callerTeIsRejectedBeforeTransmission() {
        val hits = AtomicInteger()
        val url = server { ex ->
            hits.incrementAndGet()
            ex.sendResponseHeaders(204, -1)
        }
        failed(await(start(url, headers = listOf("tE", "trailers, deflate;q=0.5"))))
        failed(await(start(url, headers = listOf("TE", "trailers"))))
        failed(await(start(url, headers = listOf("Connection", "TE", "te", "trailers"))))
        assertEquals(0, hits.get())
    }

    @Test fun stalledLookupsAreBoundedAndDoNotPinCanceledOrExpiredHttpWorkers() {
        val entered = CountDownLatch(4)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val resolver = Dns {
            calls.incrementAndGet()
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            listOf(InetAddress.getLoopbackAddress())
        }
        fun lookup(timeout: Long) = CelxHttp.start("http://example.test/".toByteArray(), "GET".toByteArray(),
            emptyArray(), byteArrayOf(), timeout, 1024, 5, 65536, 256, resolver)
        val url = server { ex -> ex.sendResponseHeaders(204, -1) }
        val requests = List(4) { lookup(if (it == 0) 1500 else 8000) }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            requests.drop(1).forEach { it.cancel() }
            // Until the system finishes those lookups, more DNS work fails without starting.
            failed(await(lookup(8000), seconds = 2))
            assertEquals(4, calls.get())
            failed(await(requests.first(), seconds = 3))
            assertEquals(204, await(start(url), seconds = 2).status)
            requests.drop(1).forEach { assertNull(it.take()) }
        } finally {
            requests.forEach { it.cancel() }
            release.countDown()
        }
    }

    @Test fun callerEncodingIsRejectedBeforeTransmission() {
        val hits = AtomicInteger()
        val url = server { ex -> hits.incrementAndGet(); ex.sendResponseHeaders(204, -1) }
        failed(await(start(url, headers = listOf("aCcEpT-EnCoDiNg", "gzip"))))
        assertEquals(0, hits.get())
    }

    @Test fun unsupportedOrUndecodedContentCodingsAreNeverDeliveredAsBodyBytes() {
        val gzip = ByteArrayOutputStream().apply {
            GZIPOutputStream(this).use { it.write("payload".toByteArray()) }
        }.toByteArray()
        val url = server { ex ->
            val encodings = when (ex.requestURI.path) {
                "/stack" -> listOf("br", "gzip")
                "/range" -> listOf("gzip")
                else -> listOf("br")
            }
            for (encoding in encodings) ex.responseHeaders.add("Content-Encoding", encoding)
            if (ex.requestMethod == "HEAD" || ex.requestURI.path == "/conditional") {
                ex.sendResponseHeaders(if (ex.requestMethod == "HEAD") 200 else 304, -1)
            } else {
                ex.sendResponseHeaders(200, gzip.size.toLong())
                ex.responseBody.write(gzip)
            }
        }
        failed(await(start(url)))
        failed(await(start("$url/stack")))
        failed(await(start("$url/range", headers = listOf("Range", "bytes=0-31"))))
        for ((status, result) in listOf(200 to await(start(url, "HEAD")), 304 to await(start("$url/conditional")))) {
            assertEquals(status, result.status)
            assertTrue(result.body.isEmpty() && result.error.isEmpty())
            assertTrue(result.headers.map { it.decodeToString() }.chunked(2).any {
                it[0].equals("Content-Encoding", true) && it[1] == "br"
            })
        }
    }

    @Test fun proxyChallengeAndRetryAfterAreDeliveredWithoutReplayingPost() {
        val hits = AtomicInteger()
        val url = server { ex ->
            hits.incrementAndGet()
            ex.responseHeaders.add("Retry-After", "0")
            ex.sendResponseHeaders(ex.requestURI.path.drop(1).toInt(), -1)
        }
        for (code in listOf(407, 503)) {
            val result = await(start("$url/$code", "POST", body = byteArrayOf(1)))
            assertEquals(code, result.status)
            assertTrue(result.error.isEmpty())
        }
        assertEquals(2, hits.get())
    }

    @Test fun cancellationSuppressesDeliveryAndTimeoutIsAcrossHops() {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val url = server { ex ->
            if (ex.requestURI.path == "/cancel") {
                arrived.countDown()
                release.await(3, TimeUnit.SECONDS)
                ex.sendResponseHeaders(200, -1)
            } else {
                Thread.sleep(150)
                ex.responseHeaders.add("Location", "/next")
                ex.sendResponseHeaders(302, -1)
            }
        }
        val request = start("$url/cancel")
        try {
            assertTrue(arrived.await(3, TimeUnit.SECONDS))
            request.cancel()
            request.cancel()
        } finally {
            release.countDown()
        }
        val before = System.nanoTime()
        failed(await(start(url, timeout = 300, redirects = 30)))
        assertTrue(System.nanoTime() - before < TimeUnit.SECONDS.toNanos(3))
        assertNull(request.take())
    }
}
