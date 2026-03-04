pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
/*
 * settings.gradle.kts
 *
 * Copyright (C) 2025-present, Celestia Development Team
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 */

rootProject.name = "Celestia"

include(":app")
include(":xrapp")
include(":LinkPreview")
include(":Celestia")
include(":base_assets")
include(":CelestiaFoundation")
include(":ZipUtils")
include(":CelestiaUI")
