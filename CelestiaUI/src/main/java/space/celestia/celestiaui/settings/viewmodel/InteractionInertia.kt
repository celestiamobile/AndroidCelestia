package space.celestia.celestiaui.settings.viewmodel

import space.celestia.celestiaui.resource.model.FeatureFlags

fun FeatureFlags.interactionInertiaEnabled(savedPreference: String?): Boolean =
    interactionInertia && savedPreference != "0"
