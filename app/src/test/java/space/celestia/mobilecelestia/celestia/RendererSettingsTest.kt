// SPDX-License-Identifier: GPL-2.0-or-later
package space.celestia.mobilecelestia.celestia

import org.junit.Assert.assertEquals
import org.junit.Test
import space.celestia.mobilecelestia.celestia.viewmodel.RendererSettings
import space.celestia.mobilecelestia.common.EdgeInsets

class RendererSettingsTest {
    private fun settings(scale: Int) = RendererSettings(
        density = 2f, fontScale = 1f, safeAreaInsets = EdgeInsets(), frameRateOption = 60,
        renderingScale = scale, enableMultisample = false, enablePresentationMultisample = false,
        shadowMapSize = 0, pickSensitivity = 10f
    )

    @Test
    fun fixedScaleCanExceedTheDisplayDensity() {
        val settings = settings(4)
        assertEquals(2f, settings.scaleFactor, 0f)
        settings.density = 4f
        assertEquals(1f, settings.scaleFactor, 0f)
        assertEquals(2f, settings.scaleFactorFor(2f), 0f)
    }

    @Test
    fun followScreenAndFixedScalesRespectFractionalDensity() {
        assertEquals(1f, settings(0).scaleFactorFor(2.75f), 0f)
        assertEquals(1f / 2.75f, settings(1).scaleFactorFor(2.75f), 0f)
        assertEquals(2f / 2.75f, settings(2).scaleFactorFor(2.75f), 0f)
        assertEquals(3f / 2.75f, settings(3).scaleFactorFor(2.75f), 0f)
        assertEquals(4f / 4.5f, settings(4).scaleFactorFor(4.5f), 0f)
    }
}
