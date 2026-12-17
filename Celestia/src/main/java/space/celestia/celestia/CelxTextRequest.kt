// SPDX-License-Identifier: GPL-2.0-or-later
package space.celestia.celestia

import androidx.annotation.Keep

@Keep
class CelxTextRequest internal constructor(
    private val handler: AppCore.TextRequestHandler,
    path: ByteArray, title: ByteArray, message: ByteArray, placeholder: ByteArray, initial: ByteArray
) {
    val scriptPath = path.decodeToString()
    val title = title.decodeToString()
    val message = message.decodeToString()
    val placeholder = placeholder.decodeToString()
    val initial = initial.decodeToString()

    @Volatile
    private var finished = false
    private var text: ByteArray? = null

    @Synchronized
    fun complete(value: String?) {
        if (finished) return
        text = value?.encodeToByteArray()
        finished = true
    }

    private fun dismiss() = handler.dismiss(this)
}
