package space.celestia.celestiaui.settings.viewmodel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import space.celestia.celestiaui.resource.model.FeatureFlags

class BloomSettingsTest {
    private val both = FeatureFlags(diffractionSpikes = true, lensFlare = true)

    @Test
    fun bloomOffHidesBothEvenWithSavedSpikes() {
        assertFalse(both.showDiffractionSpikes(0.0))
        assertFalse(both.showLensFlare(0.0, true))
    }

    @Test
    fun firstPositiveTickShowsFlareOnlyAfterSpikesAreEnabled() {
        assertTrue(both.showDiffractionSpikes(0.0001))
        assertFalse(both.showLensFlare(0.0001, false))
        assertTrue(both.showLensFlare(0.0001, true))
    }

    @Test
    fun flagsControlVisibilityIndependentlyOfSavedSettings() {
        assertFalse(FeatureFlags().showDiffractionSpikes(1.0))
        assertFalse(FeatureFlags(lensFlare = true).showLensFlare(1.0, true))
        val spikesOnly = FeatureFlags(diffractionSpikes = true)
        assertTrue(spikesOnly.showDiffractionSpikes(1.0))
        assertFalse(spikesOnly.showLensFlare(1.0, true))
    }
}
