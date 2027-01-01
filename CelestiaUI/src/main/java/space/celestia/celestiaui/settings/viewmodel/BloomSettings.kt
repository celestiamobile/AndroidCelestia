package space.celestia.celestiaui.settings.viewmodel

import space.celestia.celestiaui.resource.model.FeatureFlags
import space.celestia.celestiaui.utils.PreferenceManager

internal fun SettingsViewModel.switchValue(key: String): Boolean {
    // A hidden glare row can be recreated before its queued renderer write.
    if (key == SettingsKey.DiffractionSpikes.valueString || key == SettingsKey.LensFlare.valueString) {
        coreSettings[PreferenceManager.CustomKey(key)]?.let { return it == "1" }
    }
    return appCore.getBooleanValueForPield(key)
}

internal fun FeatureFlags.showDiffractionSpikes(strength: Double) =
    diffractionSpikes && strength > 0.0

internal fun FeatureFlags.showLensFlare(strength: Double, spikesEnabled: Boolean) =
    lensFlare && showDiffractionSpikes(strength) && spikesEnabled
