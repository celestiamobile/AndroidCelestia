// SPDX-License-Identifier: GPL-2.0-or-later
package space.celestia.celestia

import androidx.annotation.Keep
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.utf8Size
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Keep
internal class CelxHttp private constructor() {
    private class PolicyError(message: String) : IOException(message)
    private class HeaderOnly(val result: Result) : IOException()

    @Keep
    class Result(
        @JvmField val status: Int = 0,
        @JvmField val headers: Array<ByteArray> = emptyArray(),
        @JvmField val body: ByteArray = byteArrayOf(),
        @JvmField val error: ByteArray = byteArrayOf(),
    )

    interface Download {
        fun write(bytes: ByteArray, count: Int): Boolean
        fun finish(): Boolean
        fun release() {}
    }

    private class Exchange(val bytes: Int, val fields: Int, val maxBody: Int) {
        var maskedStatus: Int? = null
        var expectedLength: Int? = null

        fun check(vararg sections: Headers) {
            var remainingFields = fields
            var remainingBytes = bytes.toLong()
            for (headers in sections) {
                remainingFields -= headers.size
                if (remainingFields < 0) throw PolicyError("Too many HTTP response headers")
                for (i in 0 until headers.size) {
                    remainingBytes -= headers.name(i).utf8Size() + headers.value(i).utf8Size()
                    if (remainingBytes < 0) throw PolicyError("HTTP response headers too large")
                }
            }
        }
    }

    // Independent of application clients, their cookies, cache, proxy and authenticators.
    // Construct TLS state on a worker, not during JNI registration or a script frame.
    private object Network {
        val client = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .protocols(listOf(Protocol.HTTP_1_1))
            // Each call uses the original CELX deadline, including time queued and prior hops.
            .connectTimeout(0, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                try {
                    response.socket?.let { socket ->
                        // Response.close only closes its body, not a transferred socket.
                        socket.source.use { socket.sink.use { socket.cancel() } }
                        throw PolicyError("HTTP protocol upgrades are unsupported")
                    }
                    if (response.code == 101) {
                        throw PolicyError("HTTP protocol upgrades are unsupported")
                    }
                    if (response.code == 304 && response.body.contentLength() != 0L) {
                        // OkHttp can frame representation metadata as a body. Prevent close()
                        // from draining bytes that will never arrive on a persistent connection.
                        chain.connection()!!.socket().close()
                    }
                    val exchange = chain.request().tag(Exchange::class.java)!!
                    exchange.check(response.headers)
                    val transfer = response.headers.values("Transfer-Encoding")
                    val hasFraming = response.request.method != "HEAD" && response.code != 304 && response.code != 204
                    val decimal = normalizedLength(response.headers)
                    if (transfer.isNotEmpty() && response.request.method != "HEAD") {
                        if (response.code == 304) {
                            throw HeaderOnly(Result(304, copyHeaders(response.headers, Headers.EMPTY)))
                        }
                        val singleChunked = transfer.size == 1 && transfer[0].trim().equals("chunked", ignoreCase = true)
                        if (!singleChunked || response.code == 205) {
                            throw PolicyError("Unsupported HTTP transfer encoding")
                        }
                    }
                    exchange.expectedLength = if (decimal != null && hasFraming && transfer.isEmpty()) {
                        val limit = if (response.code == 205) 0 else exchange.maxBody
                        decimal.toIntOrNull()?.takeIf { it <= limit } ?: throw PolicyError("HTTP body too large")
                    } else null
                    // A 205 must have no payload.
                    if (response.code == 205 && exchange.expectedLength == null && response.body.source().request(1)) {
                        throw PolicyError("Unexpected content in HTTP 205 response")
                    }
                    // OkHttp otherwise throws on a direct 407 and can replay even a POST
                    // on a 503 with Retry-After: 0. Both are ordinary responses to CELX.
                    if (response.code == 407 || response.code == 503) {
                        exchange.maskedStatus = response.code
                        response.newBuilder().code(400).build()
                    } else response
                } catch (e: IOException) {
                    // Throwing from this interceptor detaches the exchange. Don't close the
                    // body here: the codec could still parse bytes buffered before socket close.
                    chain.connection()!!.socket().close()
                    throw e
                }
            }
            .build()
    }

    private var canceled = false
    private var call: Call? = null
    private var task: FutureTask<Unit>? = null
    private var result: Result? = null

    @Synchronized fun take(): Result? = result.also { result = null }

    fun cancel() {
        val active = synchronized(this) {
            canceled = true
            result = null
            task?.let {
                it.cancel(false)
                workers.remove(it)
            }
            task = null
            call.also { call = null }
        }
        active?.cancel()
    }

    private fun execute(
        first: Request, deadline: Long, maxBody: Int, maxRedirects: Int, upstream: Dns, download: Download?,
    ): Result {
        var request = first
        val exchange = first.tag(Exchange::class.java)!!
        var redirects = 0
        while (true) {
            // Canceling an unread redirect must not cancel resolution for its successor.
            val dns = CelxDns(upstream)
            val client = Network.client.newBuilder().dns(dns).eventListener(object : EventListener() {
                override fun canceled(call: Call) = dns.cancel()
            }).build()
            val nextCall = client.newCall(request)
            if (deadline - System.nanoTime() <= 0) throw PolicyError("HTTP timeout")
            nextCall.timeout().deadlineNanoTime(deadline)
            synchronized(this) {
                if (canceled) throw IOException("Canceled")
                call = nextCall
            }
            nextCall.withResponse { response ->
                val location = response.header("Location")
                if (location != null && response.code in redirectCodes) {
                    nextCall.cancel()
                    if (redirects++ >= maxRedirects) throw PolicyError("Too many HTTP redirects")
                    if (response.code != 307 && response.code != 308 && request.method != "GET" && request.method != "HEAD")
                        throw PolicyError("HTTP redirect would change the request method")
                    val url = checkedUrl(location, request.url)
                    // Reject rather than forwarding even an unrecognized credential header or body.
                    if (url.scheme != request.url.scheme || url.host != request.url.host ||
                        url.port != request.url.port) throw PolicyError("Cross-origin HTTP redirect")
                    request = request.newBuilder().url(url).build()
                } else {
                    val status = exchange.maskedStatus ?: response.code
                    val noFraming = request.method == "HEAD" || status == 204 || status == 304
                    val bodyless = noFraming || status == 205
                    val wireHeaders = response.networkResponse?.headers ?: response.headers
                    // For HEAD/304, length and encoding describe the representation, not a payload.
                    val headers = if (bodyless) wireHeaders else response.headers
                    if (!bodyless) {
                        val codings = headers.values("Content-Encoding")
                        if (codings.isNotEmpty() && !codings.singleOrNull().equals("identity", true))
                            throw PolicyError("Unsupported HTTP response content encoding")
                    }
                    val sink = download?.takeIf { status in 200..299 }
                    val output = if (download == null && !bodyless) ByteArrayOutputStream() else null
                    if (!bodyless) {
                        readBody(response.body, maxBody, exchange.expectedLength) { bytes, count ->
                            if (sink != null && !sink.write(bytes, count)) throw PolicyError("HTTP file write failed")
                            output?.write(bytes, 0, count)
                        }
                    }
                    if (exchange.expectedLength != null && response.body.contentLength() < 0) {
                        // OkHttp doesn't know the frame ended; don't drain the persistent socket.
                        nextCall.cancel()
                    }
                    val trailers = if (noFraming || exchange.expectedLength != null) Headers.EMPTY else response.trailers()
                    exchange.check(wireHeaders, trailers)
                    exchange.check(headers, trailers)
                    if (sink != null && !sink.finish()) throw PolicyError("HTTP file finalization failed")
                    if (download != null && deadline - System.nanoTime() <= 0) throw PolicyError("HTTP timeout")
                    return Result(status, copyHeaders(headers, trailers), output?.toByteArray() ?: byteArrayOf())
                }
            }
        }
    }

    companion object {
        private val workers = ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, ArrayBlockingQueue(32))
            .apply { allowCoreThreadTimeOut(true) }
        private val redirectCodes = setOf(301, 302, 303, 307, 308)

        private fun copyHeaders(headers: Headers, trailers: Headers) =
            Array((headers.size + trailers.size) * 2) { i ->
                val field = i / 2
                val section = if (field < headers.size) headers else trailers
                val index = if (field < headers.size) field else field - headers.size
                (if (i % 2 == 0) section.name(index) else section.value(index)).encodeToByteArray()
            }

        private inline fun <T> Call.withResponse(block: (Response) -> T): T = execute().use { response ->
            try {
                block(response)
            } catch (e: Exception) {
                cancel() // Abort before use closes a body that was only partially read.
                throw e
            }
        }

        private fun normalizedLength(headers: Headers): String? {
            // OkHttp frames from the last field, treating overflow and comma lists as unknown.
            var length: String? = null
            for (field in headers.values("Content-Length")) {
                for (token in field.splitToSequence(',')) {
                    val value = token.trim(' ', '\t')
                    val decimal = value.trimStart('0').ifEmpty { "0" }
                    if (value.isEmpty() || value.any { it !in '0'..'9' } ||
                        (length != null && length != decimal)) throw PolicyError("Invalid or conflicting HTTP Content-Length")
                    length = decimal
                }
            }
            return length
        }

        private inline fun readBody(
            stream: ResponseBody, maxBody: Int, expected: Int?, consume: (ByteArray, Int) -> Unit,
        ) {
            if (stream.contentLength() > maxBody) throw PolicyError("HTTP body too large")
            val buffer = ByteArray(8192)
            val source = stream.source()
            var total = 0
            while (total != expected) {
                val remaining = maxBody - total
                val wanted = expected?.let { (it - total).toLong() } ?: (remaining + 1L)
                val count = source.read(buffer, 0, minOf(buffer.size.toLong(), wanted).toInt())
                if (count < 0) {
                    if (expected != null) throw PolicyError("Incomplete HTTP body")
                    return
                }
                if (count > remaining) throw PolicyError("HTTP body too large")
                consume(buffer, count)
                total += count
            }
            // Reject already buffered excess, but never probe the wire past the declared length.
            if (source.buffer.size > 0) throw PolicyError("HTTP body exceeds Content-Length")
        }

        private fun checkedUrl(text: String, base: HttpUrl?): HttpUrl {
            val uri = URI(text)
            // OkHttp canonicalizes empty userinfo away. Check the authority before and after parsing.
            require('\\' !in text && !text.startsWith("///") && uri.rawAuthority?.contains('@') != true &&
                (!(uri.isAbsolute || base == null) || uri.rawAuthority != null)) { "Invalid HTTP URL" }
            val url = if (base == null) text.toHttpUrlOrNull() else base.resolve(text)
            require(url != null && url.host.isNotEmpty() && url.username.isEmpty() && url.password.isEmpty()) {
                "Invalid HTTP URL"
            }
            // OkHttp sends digits-and-dots hosts straight to InetAddress, bypassing CelxDns.
            if (url.host.all { it in '0'..'9' || it == '.' }) {
                val octets = url.host.split('.')
                if (octets.size != 4 || octets.any { octet ->
                        octet.length !in 1..3 || (octet.length > 1 && octet[0] == '0') || octet.toInt() > 255
                    }) throw PolicyError("Invalid numeric HTTP host")
            }
            return url
        }

        @JvmStatic private external fun writeDownload(id: Long, bytes: ByteArray?, count: Int): Boolean
        @JvmStatic private external fun releaseDownload(id: Long)

        @JvmStatic fun startNative(
            url: ByteArray, method: ByteArray, headers: Array<ByteArray>, body: ByteArray,
            timeoutMs: Long, maxBody: Int, maxRedirects: Int, maxHeaderBytes: Int, maxHeaders: Int,
            downloadId: Long, maxDownload: Int,
        ) = start(url, method, headers, body, timeoutMs, maxBody, maxRedirects, maxHeaderBytes, maxHeaders,
            download = if (downloadId == 0L) null else object : Download {
                override fun write(bytes: ByteArray, count: Int) = writeDownload(downloadId, bytes, count)
                override fun finish() = writeDownload(downloadId, null, 0)
                override fun release() = releaseDownload(downloadId)
            }, maxDownload = maxDownload)

        fun start(
            url: ByteArray, method: ByteArray, headers: Array<ByteArray>, body: ByteArray,
            timeoutMs: Long, maxBody: Int, maxRedirects: Int, maxHeaderBytes: Int, maxHeaders: Int,
            upstream: Dns = Dns.SYSTEM, download: Download? = null, maxDownload: Int = maxBody,
        ): CelxHttp {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            val handle = CelxHttp()
            val limit = if (download == null) maxBody else maxDownload
            val work = FutureTask {
                val response = try {
                    val verb = method.decodeToString(throwOnInvalidSequence = true)
                    val payload = when (verb) {
                        "GET", "HEAD" -> {
                            if (body.isNotEmpty()) throw PolicyError("Body not supported for this HTTP method")
                            null
                        }
                        "POST", "PUT", "PATCH" -> body.toRequestBody()
                        "DELETE", "OPTIONS" -> if (body.isEmpty()) null else body.toRequestBody()
                        else -> throw PolicyError("Unsupported HTTP method")
                    }
                    val builder = Request.Builder()
                        .url(checkedUrl(url.decodeToString(throwOnInvalidSequence = true), null))
                        .method(verb, payload)
                        .header("Accept-Encoding", "identity")
                        .tag(Exchange::class.java, Exchange(maxHeaderBytes, maxHeaders, limit))
                    var callerConnection = false
                    for (i in headers.indices step 2) {
                        val name = headers[i].decodeToString(throwOnInvalidSequence = true)
                        val value = headers[i + 1].decodeToString(throwOnInvalidSequence = true)
                        if (name.equals("Accept-Encoding", true)) {
                            throw PolicyError("Accept-Encoding is managed by the HTTP transport")
                        }
                        if (name.equals("TE", true)) {
                            throw PolicyError("Caller-supplied TE is unsupported")
                        }
                        if (name.equals("Expect", true)) {
                            throw PolicyError("Caller-supplied Expect is unsupported")
                        }
                        if (name.equals("Upgrade", true) || (name.equals("Connection", true) &&
                            value.split(',').any { it.trim().equals("upgrade", true) })) {
                            throw PolicyError("HTTP protocol upgrades are unsupported")
                        }
                        builder.addHeader(name, value)
                        if (name.equals("Connection", true)) callerConnection = true
                    }
                    // This client does not reuse connections.
                    if (!callerConnection) builder.header("Connection", "close")
                    handle.execute(builder.build(), deadline, limit, maxRedirects, upstream, download)
                } catch (e: HeaderOnly) {
                    e.result
                } catch (e: Exception) {
                    // Parser/connection exceptions can contain the URL or caller-supplied headers.
                    val message = when (e) {
                        is PolicyError -> e.message!!
                        is java.io.InterruptedIOException -> "HTTP timeout"
                        else -> "HTTP request failed"
                    }.encodeToByteArray()
                    Result(error = message.copyOf(minOf(message.size, maxBody)))
                } finally {
                    download?.release()
                }
                synchronized(handle) {
                    handle.task = null
                    handle.call = null
                    if (!handle.canceled) handle.result = response
                }
            }
            handle.task = work
            workers.execute(work)
            return handle
        }
    }
}
