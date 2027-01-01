// FeatureFlags.kt
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

package space.celestia.celestiaui.resource.model

data class FeatureFlags(
    val dummy: Boolean = false,
    val systemFonts: Boolean = false,
    val interactionInertia: Boolean = false,
    val meshLod: Boolean = false,
    val reverseZ: Boolean = false,
    val diffractionSpikes: Boolean = false,
    val lensFlare: Boolean = false
)
