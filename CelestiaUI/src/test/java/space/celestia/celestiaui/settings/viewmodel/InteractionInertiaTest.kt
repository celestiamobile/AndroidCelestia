package space.celestia.celestiaui.settings.viewmodel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import space.celestia.celestiaui.resource.model.FeatureFlags

class InteractionInertiaTest {
    @Test
    fun rolloutOffOverridesMissingAndSavedPreferences() {
        val flags = FeatureFlags(interactionInertia = false)
        for (preference in listOf(null, "0", "1"))
            assertFalse(flags.interactionInertiaEnabled(preference))
    }

    @Test
    fun rolloutOnDefaultsToEnabledButHonorsSavedChoice() {
        val flags = FeatureFlags(interactionInertia = true)
        assertTrue(flags.interactionInertiaEnabled(null))
        assertFalse(flags.interactionInertiaEnabled("0"))
        assertTrue(flags.interactionInertiaEnabled("1"))
    }
}
