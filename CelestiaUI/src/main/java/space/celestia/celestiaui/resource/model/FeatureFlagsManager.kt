// FeatureFlagsManager.kt
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

package space.celestia.celestiaui.resource.model

import org.json.JSONException
import org.json.JSONObject
import space.celestia.celestiaui.utils.PreferenceManager
import java.util.UUID

enum class LabFlag(val rawName: String) : PreferenceManager.Key {
    SystemFonts("systemFonts"),
    InteractionInertia("interactionInertia"),
    MeshLod("meshLod"),
    ReverseZ("reverseZ"),
    DiffractionSpikes("diffractionSpikes"),
    LensFlare("lensFlare");

    override val valueString get() = "Lab.$rawName"

    fun resolve(selection: String?, rollout: Boolean): Boolean = when (selection) {
        "1" -> true
        "-1" -> false
        else -> rollout
    }
}

class FeatureFlagsManager(
    private val resourceAPI: ResourceAPIService,
    private val preferenceManager: PreferenceManager,
    private val platform: String,
    private val distribution: suspend () -> String?,
    private val version: String
) {
    companion object {
        private val flagKeys = listOf("dummy") + LabFlag.entries.map { it.rawName }
        private val labEnabled = PreferenceManager.CustomKey("LabEnabled")
    }

    val labVisible = preferenceManager[labEnabled] == "true"

    fun unlockLab(): Boolean {
        if (labVisible || preferenceManager[labEnabled] == "true") return false
        preferenceManager[labEnabled] = "true"
        return true
    }

    fun hideLab() {
        preferenceManager[labEnabled] = null
    }

    suspend fun update(lang: String) {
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
        val rollout = try {
            JSONObject(preferenceManager[PreferenceManager.PredefinedKey.FeatureFlags] ?: "{}")
        } catch (_: JSONException) {
            JSONObject()
        }
        fun value(flag: LabFlag): Boolean {
            return flag.resolve(preferenceManager[flag], rollout.opt(flag.rawName) as? Boolean ?: false)
        }
        return FeatureFlags(
            dummy = rollout.opt("dummy") as? Boolean ?: false,
            systemFonts = value(LabFlag.SystemFonts),
            interactionInertia = value(LabFlag.InteractionInertia),
            meshLod = value(LabFlag.MeshLod),
            reverseZ = value(LabFlag.ReverseZ),
            diffractionSpikes = value(LabFlag.DiffractionSpikes),
            lensFlare = value(LabFlag.LensFlare),
        )
    }
}
