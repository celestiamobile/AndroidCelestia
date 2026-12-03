// SPDX-License-Identifier: GPL-2.0-or-later
package space.celestia.celestia

import okhttp3.Dns
import java.io.IOException
import java.util.concurrent.Semaphore

/** Per-request adapter: keep the platform resolver (including HTTPS records) off HTTP workers. */
internal class CelxDns(private val upstream: Dns) : Dns by upstream {
    private var canceled = false
    private var current: Lookup? = null

    @Synchronized fun cancel() {
        canceled = true
        current?.cancel()
    }

    @Synchronized override fun newCall(request: Dns.Request): Dns.Call =
        Lookup(request).also {
            current = it
            if (canceled) it.cancel()
        }

    private inner class Lookup(override val request: Dns.Request) : Dns.Call, Dns.Callback {
        private var stopped = false
        private var waiting: Dns.Callback? = null

        @Synchronized override fun isCanceled() = stopped

        @Synchronized override fun cancel() {
            stopped = true
            waiting?.onFailure(this, IOException("DNS lookup canceled"))
            waiting = null
        }

        override fun enqueue(callback: Dns.Callback) {
            synchronized(this) {
                if (stopped || !slots.tryAcquire()) {
                    callback.onFailure(this, IOException("DNS lookup unavailable"))
                    return
                }
                waiting = callback
            }
            try {
                upstream.newCall(request).enqueue(this)
            } catch (e: Exception) {
                onFailure(this, IOException("DNS lookup failed", e))
            }
        }

        @Synchronized override fun onRecords(call: Dns.Call, last: Boolean, records: List<Dns.Record>) {
            if (last) slots.release()
            waiting?.onRecords(this, last, records)
            if (last) waiting = null
        }

        @Synchronized override fun onFailure(call: Dns.Call, e: IOException) {
            slots.release()
            waiting?.onFailure(this, e)
            waiting = null
        }
    }

    companion object {
        // Cancellation wakes OkHttp's waiter, but a system address lookup may not be
        // interruptible. Keep its slot until the actual terminal resolver callback.
        private val slots = Semaphore(4)
    }
}
