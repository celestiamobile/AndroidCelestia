// SPDX-License-Identifier: GPL-2.0-or-later
package space.celestia.mobilecelestia.celestia

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import space.celestia.celestia.AppCore
import space.celestia.celestia.CelxTextRequest
import space.celestia.celestiaui.utils.CelestiaString

@Composable
internal fun ScriptTextDialog(core: AppCore) {
    var pending by remember(core) { mutableStateOf<CelxTextRequest?>(null) }
    DisposableEffect(core) {
        val main = Handler(Looper.getMainLooper())
        var disposed = false
        core.setTextRequestHandler(object : AppCore.TextRequestHandler {
            override fun show(request: CelxTextRequest) {
                main.post {
                    if (disposed) request.complete(null) else pending = request
                }
            }

            override fun dismiss(request: CelxTextRequest) {
                main.post {
                    if (pending === request) pending = null
                }
            }
        })
        onDispose {
            disposed = true
            core.setTextRequestHandler(null)
            pending?.complete(null)
            pending = null
        }
    }

    val request = pending ?: return
    key(request) {
        var text by remember { mutableStateOf(request.initial) }
        val focus = remember { FocusRequester() }
        fun finish(value: String?) {
            if (pending !== request) return
            pending = null
            request.complete(value)
        }
        AlertDialog(
            onDismissRequest = { finish(null) },
            title = { Text(CelestiaString("Script Input", "Title for script text input")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(request.scriptPath)
                    if (request.title.isNotEmpty()) Text(request.title)
                    if (request.message.isNotEmpty()) Text(request.message)
                    TextField(
                        value = text,
                        onValueChange = { text = it },
                        placeholder = { Text(request.placeholder) },
                        singleLine = true,
                        modifier = Modifier.focusRequester(focus)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { finish(text) }) { Text(CelestiaString("OK", "")) }
            },
            dismissButton = {
                TextButton(onClick = { finish(null) }) { Text(CelestiaString("Cancel", "")) }
            }
        )
        LaunchedEffect(request) { focus.requestFocus() }
    }
}
