// SettingsViewModel.kt
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

package space.celestia.celestiaui.settings.viewmodel

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import space.celestia.celestia.AppCore
import space.celestia.celestiafoundation.utils.FilePaths
import space.celestia.celestiaui.di.AppSettings
import space.celestia.celestiaui.di.AppSettingsNoBackup
import space.celestia.celestiaui.di.ApplicationId
import space.celestia.celestiaui.di.CoreSettings
import space.celestia.celestiaui.purchase.PurchaseManager
import space.celestia.celestiaui.pushnotification.PushNotificationRegistrar
import space.celestia.celestiaui.resource.model.FeatureFlags
import space.celestia.celestiaui.resource.model.FeatureFlagsManager
import space.celestia.celestiaui.resource.model.LabFlag
import space.celestia.celestiaui.utils.PreferenceManager
import java.util.concurrent.Executor
import javax.inject.Inject

sealed class Page {
    data object Home: Page()
    data class Common(val item: SettingsCommonItem): Page()
    data object CurrentTime: Page()
    data object RefreshRate: Page()
    data object RenderInfo: Page()
    data object DataLocation: Page()
    data object About: Page()
    data object Language: Page()
    data object PushNotifications: Page()
    data object Toolbar: Page()
    @RequiresApi(Build.VERSION_CODES.Q)
    data object Font: Page()
}

@HiltViewModel
class SettingsViewModel @Inject constructor(val appCore: AppCore, val executor: Executor, @param:AppSettings val appSettings: PreferenceManager, @param:AppSettingsNoBackup val appSettingsNoBackup: PreferenceManager, @param:CoreSettings val coreSettings: PreferenceManager, val purchaseManager: PurchaseManager, val defaultFilePaths: FilePaths, @param:ApplicationId val applicationId: String, val settingsEntryProvider: SettingsEntryProvider, val pushNotificationRegistrar: PushNotificationRegistrar, val featureFlags: FeatureFlags, val featureFlagsManager: FeatureFlagsManager) : ViewModel() {
    val backStack = mutableStateListOf<Page>(Page.Home)
    val visibilityRevision = mutableIntStateOf(0)

    fun selectionPreferences(key: PreferenceManager.Key) =
        if (key is LabFlag) appSettingsNoBackup else appSettings

    private class SliderEdit(val value: Double)
    private val pendingSliders = mutableMapOf<String, MutableState<SliderEdit?>>()

    private fun pendingSlider(key: String) =
        pendingSliders.getOrPut(key) { mutableStateOf<SliderEdit?>(null) }

    fun sliderValue(key: String): Double =
        pendingSlider(key).value?.value ?: appCore.getDoubleValueForField(key)

    fun setSliderValue(key: String, value: Double, hasLogOff: Boolean) {
        val edit = SliderEdit(value)
        val pending = pendingSlider(key)
        pending.value = edit
        coreSettings[PreferenceManager.CustomKey(key)] = value.toString()
        executor.execute {
            val wasOn = hasLogOff && appCore.getDoubleValueForField(key) > 0
            appCore.setDoubleValueForField(key, value)
            val toggled = hasLogOff && wasOn != (appCore.getDoubleValueForField(key) > 0)
            viewModelScope.launch {
                if (pending.value === edit) pending.value = null
                if (toggled) refreshSettingVisibility()
            }
        }
    }

    fun refreshSettingVisibility() {
        visibilityRevision.intValue += 1
    }

    fun setBooleanSetting(item: SettingsSwitchItem, newValue: Boolean): Boolean {
        val rolloutDisabled = item.key == SettingsKey.EnableInteractionInertia.valueString &&
            !featureFlags.interactionInertia
        val effectiveValue = newValue && !rolloutDisabled
        if (!item.volatile && !rolloutDisabled)
            coreSettings[PreferenceManager.CustomKey(item.key)] = if (newValue) "1" else "0"
        refreshSettingVisibility()
        executor.execute {
            appCore.setBooleanValueForField(item.key, effectiveValue)
        }
        return effectiveValue
    }
}