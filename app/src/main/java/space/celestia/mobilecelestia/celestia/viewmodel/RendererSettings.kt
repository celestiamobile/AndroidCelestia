package space.celestia.mobilecelestia.celestia.viewmodel

import space.celestia.mobilecelestia.common.EdgeInsets

class RendererSettings(var density: Float, var fontScale: Float, var safeAreaInsets: EdgeInsets, var frameRateOption: Int, val renderingScale: Int, val enableMultisample: Boolean, val enablePresentationMultisample: Boolean, val shadowMapSize: Int, val pickSensitivity: Float) {
    fun scaleFactorFor(displayDensity: Float): Float =
        if (renderingScale in 1..4 && displayDensity > 0f) renderingScale / displayDensity else 1f

    val scaleFactor: Float
        get() = scaleFactorFor(density)
}