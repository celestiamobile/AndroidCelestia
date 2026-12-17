// SPDX-License-Identifier: GPL-2.0-or-later
package space.celestia.mobilecelestia.celestia

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import space.celestia.celestia.AppCore

internal class ScriptSystemAccessHandler(
    private val scope: CoroutineScope,
    private val show: (String, CompletableDeferred<Int>) -> Unit
) : AppCore.SystemAccessHandler {
    private val lifetime = Job(scope.coroutineContext.job)

    override fun requestSystemAccess(scriptPath: String): Int {
        // The renderer must unblock even if the UI is cancelled before the prompt runs.
        val decision = CompletableDeferred<Int>(lifetime)
        scope.launch {
            if (decision.isActive) show(scriptPath, decision)
        }
        return try {
            runBlocking { decision.await() }
        } catch (_: CancellationException) {
            AppCore.SYSTEM_ACCESS_DENIED
        }
    }

    fun dispose() {
        lifetime.cancel()
    }
}
