// SPDX-License-Identifier: GPL-2.0-or-later
package space.celestia.mobilecelestia.celestia

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import space.celestia.celestia.AppCore

class ScriptSystemAccessHandlerTest {
    @Test(timeout = 2000)
    fun destroyedLifecycleDeniesWithoutShowingPrompt() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var shown = false
        val handler = ScriptSystemAccessHandler(scope) { _, _ -> shown = true }
        scope.cancel()
        assertEquals(AppCore.SYSTEM_ACCESS_DENIED, handler.requestSystemAccess("test.celx"))
        assertFalse(shown)
    }

    @Test(timeout = 2000)
    fun disposalDeniesPendingAndLateRequests() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var prompts = 0
        lateinit var handler: ScriptSystemAccessHandler
        handler = ScriptSystemAccessHandler(scope) { _, _ ->
            prompts++
            handler.dispose()
        }
        assertEquals(AppCore.SYSTEM_ACCESS_DENIED, handler.requestSystemAccess("pending.celx"))
        assertEquals(AppCore.SYSTEM_ACCESS_DENIED, handler.requestSystemAccess("late.celx"))
        assertEquals(1, prompts)
    }

    @Test(timeout = 2000)
    fun explicitApprovalReachesRenderer() {
        val handler = ScriptSystemAccessHandler(CoroutineScope(Dispatchers.Unconfined)) { _, decision ->
            decision.complete(AppCore.SYSTEM_ACCESS_GRANTED)
        }
        assertEquals(AppCore.SYSTEM_ACCESS_GRANTED, handler.requestSystemAccess("test.celx"))
        handler.dispose()
    }
}
