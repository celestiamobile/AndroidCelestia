// SPDX-License-Identifier: GPL-2.0-or-later
package space.celestia.celestiaui.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import space.celestia.celestia.AppCore
import space.celestia.celestia.CelxTextRequest
import space.celestia.celestiaui.utils.CelestiaString

@Composable
private fun ScriptHandlerEffect(core: AppCore, resumedOnly: Boolean, register: () -> (() -> Unit)) {
    val owner = LocalLifecycleOwner.current
    if (resumedOnly) {
        LifecycleResumeEffect(core, owner) {
            val unregister = register()
            onPauseOrDispose { unregister() }
        }
    } else {
        DisposableEffect(core, owner) {
            var unregister: (() -> Unit)? = register()
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_DESTROY) {
                    unregister?.invoke()
                    unregister = null
                }
            }
            owner.lifecycle.addObserver(observer)
            onDispose {
                owner.lifecycle.removeObserver(observer)
                unregister?.invoke()
            }
        }
    }
}

@Composable
fun ScriptSystemAccessDialog(core: AppCore, resumedOnly: Boolean = false) {
    val owner = LocalLifecycleOwner.current
    var access by remember(core, owner) { mutableStateOf<Pair<String, CompletableDeferred<Int>>?>(null) }
    ScriptHandlerEffect(core, resumedOnly) {
        val handler = ScriptSystemAccessHandler(owner.lifecycleScope) { path, decision ->
            access = path to decision
        }
        core.setSystemAccessHandler(handler)
        return@ScriptHandlerEffect {
            core.clearSystemAccessHandler(handler)
            handler.dispose()
            access = null
        }
    }

    access?.let { (scriptPath, deferred) ->
        fun finish(result: Int) {
            if (access?.second !== deferred) return
            access = null
            deferred.complete(result)
        }
        val warning = CelestiaString("This script requests permission to read/write files and execute external programs. Allowing this can be dangerous.\nDo you trust the script and want to allow this?", "Alert message for scripts requesting system access")
        SimpleAlertDialog(
            onDismissRequest = { finish(AppCore.SYSTEM_ACCESS_DENIED) },
            onConfirm = { finish(AppCore.SYSTEM_ACCESS_GRANTED) },
            title = CelestiaString("Script System Access", "Alert title for scripts requesting system access"),
            text = if (scriptPath.isEmpty()) warning else "$scriptPath\n\n$warning",
            textModifier = Modifier.verticalScroll(rememberScrollState()),
            showCancel = true
        )
    }
}

@Composable
fun ScriptTextDialog(core: AppCore, resumedOnly: Boolean = false) {
    val owner = LocalLifecycleOwner.current
    var pending by remember(core, owner) { mutableStateOf<CelxTextRequest?>(null) }
    ScriptHandlerEffect(core, resumedOnly) {
        var disposed = false
        val handler = object : AppCore.TextRequestHandler {
            override fun show(request: CelxTextRequest) {
                owner.lifecycleScope.launch {
                    if (disposed || pending != null) {
                        request.complete(null)
                    } else {
                        pending = request
                    }
                }.invokeOnCompletion { cause ->
                    if (cause != null) request.complete(null)
                }
            }

            override fun dismiss(request: CelxTextRequest) {
                owner.lifecycleScope.launch {
                    if (pending === request) pending = null
                }
            }
        }
        core.setTextRequestHandler(handler)
        return@ScriptHandlerEffect {
            disposed = true
            core.clearTextRequestHandler(handler)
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
                        modifier = Modifier.padding(top = 8.dp).focusRequester(focus)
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
