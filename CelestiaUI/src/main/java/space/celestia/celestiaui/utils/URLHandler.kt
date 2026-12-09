package space.celestia.celestiaui.utils

import android.app.Activity
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import space.celestia.celestiafoundation.utils.FileUtils
import space.celestia.celestiaui.info.model.CelestiaAction
import java.util.Locale

sealed class AppURLResult {
    data class Success(val url: AppURL): AppURLResult()
    
    sealed class Failure: AppURLResult() {
        data class InternalError(val error: Throwable) : Failure()
        data class UnsupportedFile(val filename: String) : Failure()
        data object MissingFileName : Failure()

        data object UnknownHost : Failure()
        data object UnknownPath : Failure()
        data object MissingParameter : Failure()
        data object MissingPath : Failure()
        data object UnsupportedScheme : Failure()
    }
}

sealed class AppURL {
    enum class Source {
        PushNotification,
        ExternalLink,
    }

    data class Script(val path: String): AppURL()
    data class CelURL(val url: String): AppURL()
    data class Addon(val id: String, val source: Source): AppURL()
    data class Article(val id: String, val source: Source): AppURL()
    data class Object(val path: String, val action: Action?): AppURL() {
        sealed class Action {
            data object Select: Action()
            data class SelectAnd(val action: CelestiaAction): Action()
        }
    }
    data class SetTime(val julianDay: Double): AppURL()
    
    companion object {
        suspend fun fromUri(uri: Uri, activity: Activity): AppURLResult {
            if (uri.scheme == "content") {
                return fromContentUri(uri, activity)
            } else if (uri.scheme == "cel") {
                return AppURLResult.Success(CelURL(uri.toString()))
            } else if (uri.scheme == "https") {
                if (uri.host == "celestia.mobi") {
                    val segments = uri.pathSegments.filter { it.isNotEmpty() }
                    if (segments.size >= 2 && segments[0] == "resources") {
                        when (segments[1]) {
                            "item" -> {
                                val id = if (segments.size > 2) segments[2] else uri.getQueryParameter("item")
                                if (id.isNullOrEmpty()) return AppURLResult.Failure.MissingParameter
                                return AppURLResult.Success(Addon(id, Source.ExternalLink))
                            }
                            "guide" -> {
                                val id = if (segments.size > 2) segments[2] else uri.getQueryParameter("guide")
                                if (id.isNullOrEmpty()) return AppURLResult.Failure.MissingParameter
                                return AppURLResult.Success(Article(id, Source.ExternalLink))
                            }
                            else -> {
                                return AppURLResult.Failure.UnknownPath
                            }
                        }
                    } else {
                        return AppURLResult.Failure.UnknownPath
                    }
                } else {
                    return AppURLResult.Failure.UnknownHost
                }
            } else if (uri.scheme == "celaddon") {
                if (uri.host == "item") {
                    val id = uri.getQueryParameter("item") ?: return AppURLResult.Failure.MissingParameter
                    return AppURLResult.Success(Addon(id, Source.ExternalLink))
                } else {
                    return AppURLResult.Failure.UnknownHost
                }
            } else if (uri.scheme == "celguide") {
                if (uri.host == "guide") {
                    val id = uri.getQueryParameter("guide") ?: return AppURLResult.Failure.MissingParameter
                    return AppURLResult.Success(Article(id, Source.ExternalLink))
                } else {
                    return AppURLResult.Failure.UnknownHost
                }
            } else if (uri.scheme == "celestia") {
                when (uri.host) {
                    "article" -> {
                        val id = uri.pathSegments.firstOrNull({ !it.isEmpty() }) ?: return AppURLResult.Failure.MissingParameter
                        return AppURLResult.Success(Article(id, Source.ExternalLink))
                    }
                    "addon" -> {
                        val id = uri.pathSegments.firstOrNull({ !it.isEmpty() }) ?: return AppURLResult.Failure.MissingParameter
                        return AppURLResult.Success(Addon(id, Source.ExternalLink))
                    }
                    "object" -> {
                        val path = uri.pathSegments.filter({ !it.isEmpty() }).joinToString("/")
                        if (path.isEmpty()) return AppURLResult.Failure.MissingPath
                        var action: Object.Action? = null
                        uri.getQueryParameter("action")?.let { value ->
                            objectURLActionMap[value]?.let {
                                action = it
                            }
                        }
                        return AppURLResult.Success(Object(path, action))
                    }
                    "settime" -> {
                        val julianDay = uri.getQueryParameter("julianDay")?.toDoubleOrNull()
                            ?: return AppURLResult.Failure.MissingParameter
                        return AppURLResult.Success(SetTime(julianDay))
                    }
                    else -> {
                        return AppURLResult.Failure.UnknownHost
                    }
                }
            } else {
                return AppURLResult.Failure.UnsupportedScheme
            }
        }
        
        private fun normalizeScriptName(rawName: String): String {
            var name = rawName
            val possibleFileUri = name.toUri()
            if (possibleFileUri.scheme == "file") {
                possibleFileUri.lastPathSegment?.let { name = it }
            }
            return name.substringAfterLast("/")
        }

        private fun isSupportedScriptName(name: String): Boolean =
            name.endsWith(".cel", ignoreCase = true) || name.endsWith(".celx", ignoreCase = true)

        private suspend fun fromContentUri(uri: Uri, activity: Activity): AppURLResult {
            // Content scheme, copy the resource to a temporary directory
            val displayName = withContext(Dispatchers.IO) {
                try {
                    activity.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }?.takeIf { it.isNotEmpty() }?.let(::normalizeScriptName)

            val pathName = uri.lastPathSegment?.takeIf { it.isNotEmpty() }?.let(::normalizeScriptName)

            val itemName = when {
                displayName != null && isSupportedScriptName(displayName) -> displayName
                pathName != null && isSupportedScriptName(pathName) -> pathName
                displayName != null -> return AppURLResult.Failure.UnsupportedFile(displayName)
                pathName != null -> return AppURLResult.Failure.UnsupportedFile(pathName)
                else -> return AppURLResult.Failure.MissingFileName
            }
            val cachedName = "${itemName.substringBeforeLast(".")}.${itemName.substringAfterLast(".").lowercase(Locale.ROOT)}"
            return withContext(Dispatchers.IO) {
                try {
                    val path = "${activity.cacheDir.absolutePath}/$cachedName"
                    if (!FileUtils.copyUri(activity, uri, path)) {
                        throw RuntimeException("Failed to open $itemName")
                    }
                    return@withContext AppURLResult.Success(Script(path))
                } catch (error: Throwable) {
                    return@withContext AppURLResult.Failure.InternalError(error)
                }
            }
        }

        private val objectURLActionMap = hashMapOf<String, Object.Action>(
            "select" to Object.Action.Select,
            "go" to Object.Action.SelectAnd(CelestiaAction.GoTo),
            "center" to Object.Action.SelectAnd(CelestiaAction.Center),
            "follow" to Object.Action.SelectAnd(CelestiaAction.Follow),
            "chase" to Object.Action.SelectAnd(CelestiaAction.Chase),
            "track" to Object.Action.SelectAnd(CelestiaAction.Track),
            "syncOrbit" to Object.Action.SelectAnd(CelestiaAction.SyncOrbit),
            "lock" to Object.Action.SelectAnd(CelestiaAction.Lock),
            "land" to Object.Action.SelectAnd(CelestiaAction.GoToSurface),
        )

    }
}