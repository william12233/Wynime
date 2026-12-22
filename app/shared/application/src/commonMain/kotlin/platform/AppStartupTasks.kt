package com.wynime.app.platform

import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.utils.platform.currentPlatform

object AppStartupTasks {
    fun printVersions() {
        logger.info { "Wynime started. platform: ${currentPlatform()}, version: ${currentWynimeBuildConfig.versionName}, isDebug: ${currentWynimeBuildConfig.isDebug}" }
    }

    private val logger = logger<AppStartupTasks>()
}
