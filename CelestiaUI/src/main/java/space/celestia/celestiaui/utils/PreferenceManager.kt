// PreferenceManager.kt
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

package space.celestia.celestiaui.utils

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences

class PreferenceManager(context: Context, name: String) {
    private val sp: SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private var et: SharedPreferences.Editor? = null

    interface Key {
        val valueString: String
    }

    enum class PredefinedKey : Key {
        DataVersion,
        OnboardMessage,
        ControlViewRestoreHintAcknowledged,
        DataDirPath,
        ConfigFilePath,
        FullDPI,
        RenderingScale,
        MSAA,
        PresentationMSAA,
        FrameRateOption,
        Language,
        PrivacyPolicyAccepted,
        LastNewsID,
        RecentSearches,
        ControllerRemapA,
        ControllerRemapB,
        ControllerRemapX,
        ControllerRemapY,
        ControllerRemapLT,
        ControllerRemapLB,
        ControllerRemapRT,
        ControllerRemapRB,
        ControllerRemapL3,
        ControllerRemapR3,
        ControllerRemapDpadLeft,
        ControllerRemapDpadUp,
        ControllerRemapDpadRight,
        ControllerRemapDpadDown,
        ControllerInvertX,
        ControllerInvertY,
        ControllerEnableLeftThumbstick,
        ControllerEnableRightThumbstick,
        ContextMenu,
        TwoFingerPanAndRotation,
        PickSensitivity,
        NormalFontPath,
        NormalFontIndex,
        BoldFontPath,
        BoldFontIndex,
        ToolbarItems,
        MigrationSourceDirectory,
        MigrationTargetDirectory,
        UseMediaDirForAddons,
        DetectVirtualDisplay,
        LocalSettingMigration,
        FeatureFlags,
        DeviceID,
        PushNotificationsAsked,
        PushWeeklyAddon,
        PushLatestNews,
        PushFeaturedAddon,
        FCMToken,
        ShadowMapSize,
        ResolutionMultiplier,
        MixedImmersion
        ;

        override val valueString: String
            get() = toString()
    }

    class CustomKey(val key: String) : Key {
        override val valueString: String
            get() = key
    }

    operator fun get(key: Key): String? {
        return sp.getString(key.valueString, null)
    }

    @SuppressLint("CommitPrefEdits")
    fun startEditing() {
        et = sp.edit()
    }

    fun stopEditing(writeImmediately: Boolean = false) {
        val editor = et ?: return
        if (writeImmediately) {
            editor.commit()
        } else {
            editor.apply()
        }
        et = null
    }

    @SuppressLint("CommitPrefEdits")
    operator fun set(key: Key, value: String?) {
        val needEditor = et == null

        val editor = if (needEditor) sp.edit() else et
        editor?.putString(key.valueString, value)

        if (needEditor) { editor?.apply() }
    }
}