// FeatureFlagsManager.kt
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

package space.celestia.celestiaui.resource.model

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import space.celestia.celestiaui.utils.PreferenceManager
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

class FeatureFlagsManager(
    private val resourceAPI: ResourceAPIService,
    private val preferenceManager: PreferenceManager,
    private val platform: String,
    private val distribution: suspend () -> String?,
    private val version: String,
    private val overrideFile: File
) {
    companion object {
        // Add new flag keys here
        private val flagKeys = listOf("dummy", "systemFonts", "interactionInertia", "meshLod", "reverseZ")
        private val overrideStorageKey = PreferenceManager.CustomKey("FeatureFlagOverrides")
    }

    suspend fun update(lang: String) {
        val overrides = withContext(Dispatchers.IO) { localOverrides().toString() }
        preferenceManager[overrideStorageKey] = overrides

        try {
            val result = resourceAPI.features(platform = platform, distribution = distribution(), lang = lang, version = version)

            val deviceIdKey = PreferenceManager.PredefinedKey.DeviceID
            val deviceId = preferenceManager[deviceIdKey] ?: run {
                val newId = UUID.randomUUID().toString()
                preferenceManager[deviceIdKey] = newId
                newId
            }

            val evaluated = mutableMapOf<String, Boolean>()
            for (key in flagKeys) {
                val progress = result[key] ?: continue
                val combined = deviceId + key
                val seed = (combined.hashCode().toLong() and 0xFFFFFFFFL).toDouble() / 0xFFFFFFFFL.toDouble()
                evaluated[key] = seed < progress
            }

            val json = JSONObject()
            for (key in flagKeys)
                json.put(key, evaluated[key] ?: false)
            preferenceManager[PreferenceManager.PredefinedKey.FeatureFlags] = json.toString()
        } catch (_: Throwable) {}
    }

    fun get(): FeatureFlags {
        val evaluated = mutableMapOf<String, Boolean>()
        for (storageKey in listOf(PreferenceManager.PredefinedKey.FeatureFlags, overrideStorageKey)) {
            val stored = preferenceManager[storageKey] ?: continue
            try {
                val json = JSONObject(stored)
                for (key in flagKeys) {
                    val value = json.opt(key)
                    if (value is Boolean)
                        evaluated[key] = value
                }
            } catch (_: JSONException) {}
        }
        return FeatureFlags(
            dummy = evaluated["dummy"] ?: false,
            systemFonts = evaluated["systemFonts"] ?: false,
            interactionInertia = evaluated["interactionInertia"] ?: false,
            meshLod = evaluated["meshLod"] ?: false,
            reverseZ = evaluated["reverseZ"] ?: false,
        )
    }

    private fun localOverrides(): JSONObject {
        val evaluated = JSONObject()
        try {
            val overrides = JSONObject(overrideFile.readText())
            for (key in flagKeys) {
                if (!overrides.has(key)) continue
                val value = overrides.get(key)
                if (value is Boolean)
                    evaluated.put(key, value)
                else
                    Log.w("FeatureFlagsManager", "Ignoring non-Boolean feature flag override: $key")
            }
        } catch (error: FileNotFoundException) {
            if (overrideFile.exists() || overrideFile.parentFile?.canRead() == false)
                Log.e("FeatureFlagsManager", "Unable to read feature flag overrides: $overrideFile", error)
        } catch (error: IOException) {
            Log.e("FeatureFlagsManager", "Unable to read feature flag overrides: $overrideFile", error)
        } catch (error: JSONException) {
            Log.e("FeatureFlagsManager", "Invalid feature flag overrides: $overrideFile", error)
        }
        return evaluated
    }
}
