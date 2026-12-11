// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2026 Uwe Trottmann <uwe@uwetrottmann.com>

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.dsl.CommonExtension

fun CommonExtension.configureAndroid() {
    compileSdk = 37 // Android 17 (CINNAMON_BUN)
    defaultConfig.minSdk = 23 // Android 6 (M)

    compileOptions.apply {
        encoding = "UTF-8"
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    // For CI: print reports to standard output (report files are not public)
    lint.printTextReport = true
}

extensions.findByType<ApplicationExtension>()?.apply {
    configureAndroid()
    defaultConfig.targetSdk = 37 // Android 17 (CINNAMON_BUN)
}

extensions.findByType<LibraryExtension>()?.apply {
    configureAndroid()
    // Should match with application configuration
    lint.targetSdk = 37
    testOptions.targetSdk = 37
}
